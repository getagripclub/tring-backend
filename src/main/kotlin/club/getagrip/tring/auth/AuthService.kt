package club.getagrip.tring.auth

import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import club.getagrip.tring.time.StorageClock
import org.slf4j.LoggerFactory
import org.springframework.dao.DuplicateKeyException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

@Service
class AuthService(
    private val users: UserRepository,
    private val socialAccounts: SocialAccountRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val loginSessions: LoginSessions,
    private val accessTokens: AccessTokens,
    private val properties: AuthProperties,
    private val oauthProperties: OAuthProperties,
    private val identities: OAuthIdentityVerifier,
    private val clock: StorageClock,
    private val providerRevocation: ProviderAccountRevocation,
    private val transactionScope: TransactionUserScope,
    transactionManager: PlatformTransactionManager,
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    private val transactions = TransactionTemplate(transactionManager)

    fun loginWithProvider(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
    ): TokenResponse {
        if (!oauthProperties.isConfigured(provider)) {
            throw OAuthProviderNotConfiguredException(provider)
        }
        val identity = verify(provider, request)
        val subject = oauthSubject(identity.providerUserId) ?: throw InvalidOAuthTokenException()
        val now = clock.instant()
        return checkNotNull(
            transactions.execute {
                val user = findOrCreate(provider, subject, identity, request.name, now)
                val sessionId = loginSessions.start(user.id, request.device, provider, now)
                val refresh =
                    refreshTokens.insert(
                        userId = user.id,
                        familyId = sessionId,
                        expiresAt = now.plus(properties.refreshTtl),
                        createdAt = now,
                    )
                tokenResponse(user, sessionId, refresh)
            },
        ) { "oauth login transaction returned null" }
    }

    // Reuse detection revokes the family and then rejects. That update must commit.
    @Transactional(noRollbackFor = [InvalidRefreshTokenException::class])
    fun refresh(rawRefreshToken: String): TokenResponse {
        val hash = TokenHasher.sha256(rawRefreshToken)
        val presented = refreshTokens.findUnexpiredByHash(hash, clock.instant()) ?: throw InvalidRefreshTokenException()
        // A replay of an ancestor must not miss a descendant inserted by a concurrent rotation.
        val user = users.lockById(presented.userId) ?: throw InvalidRefreshTokenException()
        val now = clock.instant()
        // A revoked or expired session is not allowed to mint fresh tokens.
        if (!loginSessions.isActive(user.id, presented.familyId, now)) {
            throw InvalidRefreshTokenException()
        }
        // Atomically check hash, expiry, and revocation, then consume the valid token.
        val claimed = refreshTokens.claimActive(hash, now)
        if (claimed != null) {
            val issued =
                refreshTokens.insert(
                    userId = user.id,
                    familyId = claimed.familyId,
                    expiresAt = now.plus(properties.refreshTtl),
                    createdAt = now,
                )
            loginSessions.markTokenIssued(user.id, claimed.familyId, now)
            return tokenResponse(user, claimed.familyId, issued)
        }
        val existing = refreshTokens.findUnexpiredByHash(hash, now)
        if (existing?.revokedAt != null) {
            loginSessions.revoke(user.id, existing.familyId, now)
            log.warn("Refresh token reuse detected; revoked the family")
        }
        // Expiration is enforced by the claim, independently of asynchronous database cleanup.
        throw InvalidRefreshTokenException()
    }

    @Transactional
    fun logout(rawRefreshToken: String) {
        val hash = TokenHasher.sha256(rawRefreshToken)
        val presented = refreshTokens.findUnexpiredByHash(hash, clock.instant()) ?: return
        // Serialize with rotation/replay, so logout cannot miss a newly inserted descendant.
        users.lockById(presented.userId) ?: return
        val now = clock.instant()
        val existing = refreshTokens.findUnexpiredByHash(hash, now) ?: return
        loginSessions.revoke(existing.userId, existing.familyId, now)
    }

    fun deleteCurrentUser(request: AccountDeletionRequest): OAuthRevocationStatus {
        val authentication = SecurityContextHolder.getContext().authentication
        val userId = currentUserId()
        val sessionId = authentication?.details as? UUID ?: throw AuthenticationRequiredException()
        val provider = OAuthProvider.fromPath(request.provider) ?: throw UnsupportedOAuthProviderException()
        if (!oauthProperties.isConfigured(provider)) {
            throw OAuthProviderNotConfiguredException(provider)
        }
        val identity = verify(provider, OAuthLoginRequest(token = request.token, nonce = request.nonce))
        val subject = oauthSubject(identity.providerUserId) ?: throw InvalidOAuthTokenException()
        val account = socialAccounts.find(provider, subject)
        if (account?.userId != userId) {
            throw InvalidOAuthTokenException()
        }
        // Provider preflight verifies any separate credential before acquiring the account lock.
        // The externally irreversible unlink is deferred until the local transaction commits.
        val prepared = providerRevocation.prepare(account, request)
        transactions.executeWithoutResult {
            users.lockById(userId) ?: throw AuthenticationRequiredException()
            if (!loginSessions.isActive(userId, sessionId, clock.instant())) {
                throw AuthenticationRequiredException()
            }
            val currentAccount = socialAccounts.find(provider, subject)
            if (currentAccount == null || currentAccount.id != account.id || currentAccount.userId != userId) {
                throw InvalidOAuthTokenException()
            }
            transactionScope.bind(userId)
            check(users.delete(userId) == 1)
        }
        val result =
            try {
                prepared.complete()
            } catch (_: RuntimeException) {
                // The account is already gone; never signal that deletion rolled back
                // because an unexpected provider-adapter failure happened afterward.
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            }
        if (result == OAuthRevocationStatus.MANUAL_ACTION_REQUIRED) {
            log.warn("{} account deleted; provider revocation not confirmed", provider.displayName)
        }
        return result
    }

    fun authenticateIdentity(rawAccessToken: String): AccessTokenIdentity? {
        val identity = accessTokens.verify(rawAccessToken) ?: return null
        return identity.takeIf {
            loginSessions.isActive(it.userId, it.sessionId, clock.instant())
        }
    }

    fun currentUserId(): UUID {
        val authentication = SecurityContextHolder.getContext().authentication ?: throw AuthenticationRequiredException()
        if (!authentication.isAuthenticated || authentication.authorities.none { it.authority == "ROLE_USER" }) {
            throw AuthenticationRequiredException()
        }
        return authentication.principal as? UUID ?: throw AuthenticationRequiredException()
    }

    @Transactional(readOnly = true)
    fun currentUser(): UserResponse {
        val user = users.findById(currentUserId()) ?: throw AuthenticationRequiredException()
        return user.toResponse()
    }

    private fun verify(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
    ): OAuthIdentity =
        try {
            identities.verify(provider, request, oauthProperties.clientIds(provider)).also {
                moduleStatus?.observe(provider.loginModule, RuntimeState.UP, RuntimeReason.SUCCEEDED)
            }
        } catch (_: OAuthTokenRejectedException) {
            throw InvalidOAuthTokenException()
        } catch (ex: OAuthProviderUnavailableException) {
            moduleStatus?.observe(provider.loginModule, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
            log.warn("{} sign-in is unavailable ({})", provider.displayName, ex.javaClass.simpleName)
            throw OAuthSignInUnavailableException(provider)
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
        // Registration and session issuance share the same transaction. A duplicate
        // social account rejects this request and rolls back the new user as well.
        users.insert(user)
        try {
            socialAccounts.insert(account)
        } catch (_: DuplicateKeyException) {
            throw AccountAlreadyRegisteredException()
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
        val current =
            users.lockById(account.userId) ?: throw AuthenticationRequiredException()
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
        sessionId: UUID,
        refreshToken: String,
    ): TokenResponse =
        TokenResponse(
            accessToken = accessTokens.issue(user.id, sessionId),
            refreshToken = refreshToken,
            tokenType = "Bearer",
            expiresIn = properties.accessTtl.toSeconds(),
            user = user.toResponse(),
        )

    private fun StoredUser.toResponse(): UserResponse = UserResponse(id = id, email = email, nickname = nickname, createdAt = createdAt)

    private companion object {
        val log = LoggerFactory.getLogger(AuthService::class.java)
    }
}
