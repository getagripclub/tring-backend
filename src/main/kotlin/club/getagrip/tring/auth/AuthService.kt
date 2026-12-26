package club.getagrip.tring.auth

import club.getagrip.tring.time.StorageClock
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

class AuthRejectedException(
    val status: HttpStatus,
    message: String,
) : RuntimeException(message)

@Service
class AuthService(
    private val users: UserRepository,
    private val socialAccounts: SocialAccountRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val accessTokens: AccessTokens,
    private val properties: AuthProperties,
    private val oauthProperties: OAuthProperties,
    private val identities: OAuthIdentityVerifier,
    private val clock: StorageClock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(transactionManager)
    private val newUserTransactions =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    fun loginWithProvider(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
    ): TokenResponse {
        if (!oauthProperties.isConfigured(provider)) {
            throw AuthRejectedException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "${provider.displayName} sign-in is not configured",
            )
        }
        val identity = verify(provider, request)
        val subject = oauthSubject(identity.providerUserId) ?: throw invalidToken()
        val now = clock.instant()
        return checkNotNull(
            transactions.execute {
                val user = findOrCreate(provider, subject, identity, request.name, now)
                val refresh =
                    refreshTokens.insert(
                        userId = user.id,
                        familyId = UUID.randomUUID(),
                        expiresAt = now.plus(properties.refreshTtl),
                        createdAt = now,
                    )
                tokenResponse(user, refresh)
            },
        ) { "oauth login transaction returned null" }
    }

    // Reuse detection revokes the family and then rejects. That update must commit.
    @Transactional(noRollbackFor = [AuthRejectedException::class])
    fun refresh(rawRefreshToken: String): TokenResponse {
        val now = clock.instant()
        val hash = TokenHasher.sha256(rawRefreshToken)
        if (refreshTokens.claimActive(hash, now)) {
            val existing = refreshTokens.findByHash(hash) ?: throw invalidRefresh()
            val user = users.findById(existing.userId) ?: throw invalidRefresh()
            val issued =
                refreshTokens.insert(
                    userId = user.id,
                    familyId = existing.familyId,
                    expiresAt = now.plus(properties.refreshTtl),
                    createdAt = now,
                )
            return tokenResponse(user, issued)
        }
        val existing = refreshTokens.findByHash(hash)
        if (existing?.revokedAt != null) {
            refreshTokens.revokeFamily(existing.familyId, now)
            log.warn(
                "Refresh token reuse detected for user {} family {}; revoked the family",
                existing.userId,
                existing.familyId,
            )
        } else if (existing != null) {
            refreshTokens.deleteByHash(hash)
        }
        throw invalidRefresh()
    }

    @Transactional
    fun logout(rawRefreshToken: String) {
        refreshTokens.deleteByHash(TokenHasher.sha256(rawRefreshToken))
    }

    @Transactional(readOnly = true)
    fun currentUser(): UserResponse {
        val principal = SecurityContextHolder.getContext().authentication?.principal
        val userId =
            principal as? UUID
                ?: throw AuthRejectedException(HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
        val user =
            users.findById(userId)
                ?: throw AuthRejectedException(HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
        return user.toResponse()
    }

    private fun verify(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
    ): OAuthIdentity =
        try {
            identities.verify(provider, request, oauthProperties.clientIds(provider))
        } catch (_: OAuthTokenRejectedException) {
            throw invalidToken()
        } catch (ex: OAuthProviderUnavailableException) {
            log.warn("{} sign-in is unavailable ({})", provider.displayName, ex.javaClass.simpleName)
            throw AuthRejectedException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "${provider.displayName} sign-in is unavailable",
            )
        }

    private fun findOrCreate(
        provider: OAuthProvider,
        subject: String,
        identity: OAuthIdentity,
        requestedName: String?,
        now: Instant,
    ): StoredUser {
        val email = oauthEmail(identity.email)
        val providerNickname = oauthNickname(identity.nickname)
        val existing = socialAccounts.find(provider, subject)
        if (existing != null) {
            return updateExisting(provider, existing, email, providerNickname, now)
        }
        val nickname =
            if (provider == OAuthProvider.APPLE) {
                oauthNickname(requestedName) ?: providerNickname
            } else {
                providerNickname
            }
        val user =
            StoredUser(
                id = UUID.randomUUID(),
                email = email,
                nickname = nickname,
                createdAt = now,
            )
        val account =
            StoredSocialAccount(
                id = UUID.randomUUID(),
                userId = user.id,
                provider = provider.path,
                providerUserId = subject,
                createdAt = now,
                updatedAt = now,
            )
        // The insert commits on its own. A concurrent login that loses the unique
        // (provider, provider user id) race rolls that transaction back, and this
        // one loads the row that won. Catching the failure in the outer transaction
        // would mark it rollback-only and drop the refresh token.
        try {
            newUserTransactions.execute {
                users.insert(user)
                socialAccounts.insert(account)
                null
            }
        } catch (_: DataIntegrityViolationException) {
            val raced = socialAccounts.find(provider, subject) ?: throw couldNotCreate()
            return users.findById(raced.userId) ?: throw couldNotCreate()
        }
        return user
    }

    private fun updateExisting(
        provider: OAuthProvider,
        account: StoredSocialAccount,
        email: String?,
        providerNickname: String?,
        now: Instant,
    ): StoredUser {
        val current = users.findById(account.userId) ?: throw AuthRejectedException(HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
        val nickname =
            if (provider == OAuthProvider.APPLE) {
                current.nickname
            } else {
                providerNickname ?: current.nickname
            }
        val updatedEmail = email ?: current.email
        if (updatedEmail != current.email || nickname != current.nickname) {
            users.updateProfile(current.id, updatedEmail, nickname)
        }
        socialAccounts.touch(account.id, now)
        return current.copy(email = updatedEmail, nickname = nickname)
    }

    private fun tokenResponse(
        user: StoredUser,
        refreshToken: String,
    ): TokenResponse =
        TokenResponse(
            accessToken = accessTokens.issue(user.id),
            refreshToken = refreshToken,
            tokenType = "Bearer",
            expiresIn = properties.accessTtl.toSeconds(),
            user = user.toResponse(),
        )

    private fun StoredUser.toResponse(): UserResponse = UserResponse(id = id, email = email, nickname = nickname, createdAt = createdAt)

    private fun invalidToken(): AuthRejectedException = AuthRejectedException(HttpStatus.UNAUTHORIZED, INVALID_OAUTH)

    private fun invalidRefresh(): AuthRejectedException = AuthRejectedException(HttpStatus.UNAUTHORIZED, "Refresh token is invalid")

    private fun couldNotCreate(): AuthRejectedException = AuthRejectedException(HttpStatus.CONFLICT, "Could not create the account")

    private companion object {
        const val INVALID_OAUTH = "OAuth token is invalid"
        const val AUTH_REQUIRED = "Authentication is required"
        val log = LoggerFactory.getLogger(AuthService::class.java)
    }
}
