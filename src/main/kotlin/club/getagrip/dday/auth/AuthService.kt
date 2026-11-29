package club.getagrip.dday.auth

import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.Locale
import java.util.UUID

class AuthRejectedException(
    val status: HttpStatus,
    message: String,
) : RuntimeException(message)

@Service
class AuthService(
    private val users: UserRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val accessTokens: AccessTokens,
    private val passwordEncoder: PasswordEncoder,
    private val properties: AuthProperties,
) {
    private val clock: Clock = Clock.systemUTC()
    private val dummyHash: String = encode("dummy-password-not-used")

    @Transactional
    fun signup(
        email: String,
        password: String,
    ): TokenResponse {
        val normalized = normalizeEmail(email)
        if (normalized.length > MAX_EMAIL_LENGTH || !EMAIL.matches(normalized)) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "email must be a valid email address")
        }
        validatePassword(password)
        if (users.findByEmail(normalized) != null) {
            throw AuthRejectedException(HttpStatus.CONFLICT, EMAIL_TAKEN)
        }
        val now = clock.instant()
        val user =
            StoredUser(
                id = UUID.randomUUID(),
                email = normalized,
                passwordHash = encode(password),
                createdAt = now,
            )
        try {
            users.insert(user)
        } catch (_: DataIntegrityViolationException) {
            throw AuthRejectedException(HttpStatus.CONFLICT, EMAIL_TAKEN)
        }
        val refresh =
            refreshTokens.insert(
                userId = user.id,
                familyId = UUID.randomUUID(),
                expiresAt = now.plus(properties.refreshTtl),
                createdAt = now,
            )
        return tokenResponse(user, refresh)
    }

    @Transactional
    fun login(
        email: String,
        password: String,
    ): TokenResponse {
        val normalized = normalizeEmail(email)
        if (normalized.isEmpty() || normalized.length > MAX_EMAIL_LENGTH) {
            throw AuthRejectedException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN)
        }
        val user = users.findByEmail(normalized)
        val hash = user?.passwordHash ?: dummyHash
        val matches = passwordEncoder.matches(password, hash)
        if (user == null || !matches) {
            throw AuthRejectedException(HttpStatus.UNAUTHORIZED, INVALID_LOGIN)
        }
        val now = clock.instant()
        val refresh =
            refreshTokens.insert(
                userId = user.id,
                familyId = UUID.randomUUID(),
                expiresAt = now.plus(properties.refreshTtl),
                createdAt = now,
            )
        return tokenResponse(user, refresh)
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

    private fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

    private fun encode(password: String): String = checkNotNull(passwordEncoder.encode(password)) { "password encoder returned null" }

    private fun validatePassword(password: String) {
        if (password.length !in PASSWORD_MIN..PASSWORD_MAX ||
            password.toByteArray(Charsets.UTF_8).size > PASSWORD_MAX
        ) {
            throw AuthRejectedException(
                HttpStatus.BAD_REQUEST,
                "password must be between $PASSWORD_MIN and $PASSWORD_MAX characters",
            )
        }
    }

    private fun invalidRefresh(): AuthRejectedException = AuthRejectedException(HttpStatus.UNAUTHORIZED, "Refresh token is invalid")

    private fun StoredUser.toResponse(): UserResponse = UserResponse(id = id, email = email, createdAt = createdAt)

    private companion object {
        const val EMAIL_TAKEN = "Email is already registered"
        const val INVALID_LOGIN = "Invalid email or password"
        const val AUTH_REQUIRED = "Authentication is required"
        const val MAX_EMAIL_LENGTH = 320
        const val PASSWORD_MIN = 8
        const val PASSWORD_MAX = 72
        val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
        val log = LoggerFactory.getLogger(AuthService::class.java)
    }
}
