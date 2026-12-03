package club.getagrip.dday.auth.service

import club.getagrip.dday.auth.config.AuthProperties
import club.getagrip.dday.auth.config.OAuthProperties
import club.getagrip.dday.auth.domain.OAuthIdentity
import club.getagrip.dday.auth.domain.OAuthIdentityVerifier
import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.domain.OAuthProviderUnavailableException
import club.getagrip.dday.auth.domain.OAuthTokenRejectedException
import club.getagrip.dday.auth.domain.StoredSocialAccount
import club.getagrip.dday.auth.domain.StoredUser
import club.getagrip.dday.auth.domain.oauthEmail
import club.getagrip.dday.auth.domain.oauthNickname
import club.getagrip.dday.auth.domain.oauthSubject
import club.getagrip.dday.auth.dto.OAuthLoginRequest
import club.getagrip.dday.auth.dto.TokenResponse
import club.getagrip.dday.auth.dto.UserResponse
import club.getagrip.dday.auth.repository.LinkedSocialAccount
import club.getagrip.dday.auth.repository.RefreshTokenRepository
import club.getagrip.dday.auth.repository.SocialAccountRepository
import club.getagrip.dday.auth.repository.TokenHasher
import club.getagrip.dday.auth.repository.UserRepository
import club.getagrip.dday.common.error.RequestRejectedException
import club.getagrip.dday.common.time.StorageClock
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
            throw RequestRejectedException(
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

    @Transactional(noRollbackFor = [RequestRejectedException::class])
    fun refresh(rawRefreshToken: String): TokenResponse {
        val now = clock.instant()
        val hash = TokenHasher.sha256(rawRefreshToken)
        if (refreshTokens.claimActive(hash, now)) {
            val session = refreshTokens.findSession(hash) ?: throw invalidRefresh()
            val issued =
                refreshTokens.insert(
                    userId = session.user.id,
                    familyId = session.token.familyId,
                    expiresAt = now.plus(properties.refreshTtl),
                    createdAt = now,
                )
            return tokenResponse(session.user, issued)
        }
        val session = refreshTokens.findSession(hash)
        if (session?.token?.revokedAt != null) {
            refreshTokens.revokeFamily(session.token.familyId, now)
            log.warn(
                "Refresh token reuse detected for user {} family {}; revoked the family",
                session.token.userId,
                session.token.familyId,
            )
        } else if (session != null) {
            refreshTokens.deleteByHash(hash)
        }
        throw invalidRefresh()
    }

    @Transactional
    fun logout(rawRefreshToken: String) {
        refreshTokens.deleteByHash(TokenHasher.sha256(rawRefreshToken))
    }

    fun currentUserId(): UUID {
        val principal = SecurityContextHolder.getContext().authentication?.principal
        return principal as? UUID
            ?: throw RequestRejectedException(HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
    }

    @Transactional(readOnly = true)
    fun currentUser(): UserResponse {
        val user =
            users.findById(currentUserId())
                ?: throw RequestRejectedException(HttpStatus.UNAUTHORIZED, AUTH_REQUIRED)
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
            throw RequestRejectedException(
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
        val existing = socialAccounts.findWithUser(provider, subject)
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

        try {
            newUserTransactions.execute {
                users.insert(user)
                socialAccounts.insert(account)
                null
            }
        } catch (_: DataIntegrityViolationException) {
            val raced = socialAccounts.findWithUser(provider, subject) ?: throw couldNotCreate()
            return raced.user
        }
        return user
    }

    private fun updateExisting(
        provider: OAuthProvider,
        linked: LinkedSocialAccount,
        email: String?,
        providerNickname: String?,
        now: Instant,
    ): StoredUser {
        val current = linked.user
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
        socialAccounts.touch(linked.account.id, now)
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

    private fun invalidToken(): RequestRejectedException = RequestRejectedException(HttpStatus.UNAUTHORIZED, INVALID_OAUTH)

    private fun invalidRefresh(): RequestRejectedException = RequestRejectedException(HttpStatus.UNAUTHORIZED, "Refresh token is invalid")

    private fun couldNotCreate(): RequestRejectedException = RequestRejectedException(HttpStatus.CONFLICT, "Could not create the account")

    private companion object {
        const val INVALID_OAUTH = "OAuth token is invalid"
        const val AUTH_REQUIRED = "Authentication is required"
        val log = LoggerFactory.getLogger(AuthService::class.java)
    }
}
