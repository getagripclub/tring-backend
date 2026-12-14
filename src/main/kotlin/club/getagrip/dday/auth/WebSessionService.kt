package club.getagrip.dday.auth

import club.getagrip.dday.time.StorageClock
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.UUID

@Service
class WebSessionService(
    private val webSessions: WebSessionRepository,
    private val users: UserRepository,
    private val clock: StorageClock,
) {
    private val random = SecureRandom()

    @Transactional
    fun issueHandoff(
        userId: UUID,
        challenge: String,
    ): String {
        if (!isSha256UrlValue(challenge)) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "Challenge must be an unpadded base64url SHA-256 digest")
        }
        if (users.findById(userId) == null) {
            throw AuthRejectedException(HttpStatus.UNAUTHORIZED, JsonSecurityErrors.AUTH_REQUIRED)
        }
        val now = clock.instant()
        val code = newOpaqueToken()
        webSessions.deleteExpiredHandoffs(now)
        webSessions.insertHandoff(TokenHasher.sha256(code), challenge, userId, now.plus(HANDOFF_TTL))
        return code
    }

    @Transactional
    fun exchangeHandoff(
        code: String,
        verifier: String,
        previousSession: String?,
    ): String {
        if (!isSha256UrlValue(code) || !VERIFIER_PATTERN.matches(verifier)) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "Code or verifier format is invalid")
        }
        val codeHash = TokenHasher.sha256(code)
        val challenge = TokenHasher.s256(verifier)
        val now = clock.instant()
        val userId = webSessions.findHandoffUser(codeHash, challenge, now) ?: throw invalidHandoff()
        // Only one competing transaction can delete the matching live row.
        if (!webSessions.consumeHandoff(codeHash, challenge, now)) {
            throw invalidHandoff()
        }
        val session = newOpaqueToken()
        webSessions.deleteExpiredSessions(now)
        if (previousSession != null && isSha256UrlValue(previousSession)) {
            webSessions.deleteSession(TokenHasher.sha256(previousSession))
        }
        webSessions.insertSession(TokenHasher.sha256(session), userId, now.plus(SESSION_TTL))
        return session
    }

    fun sessionUser(session: String): UUID? =
        if (isSha256UrlValue(session)) webSessions.findSessionUser(TokenHasher.sha256(session), clock.instant()) else null

    @Transactional
    fun logout(session: String?) {
        if (session != null && isSha256UrlValue(session)) {
            webSessions.deleteSession(TokenHasher.sha256(session))
        }
    }

    private fun newOpaqueToken(): String = ENCODER.encodeToString(ByteArray(32).also(random::nextBytes))

    private fun isSha256UrlValue(value: String): Boolean =
        SHA256_URL_PATTERN.matches(value) && ENCODER.encodeToString(DECODER.decode(value)) == value

    private fun invalidHandoff(): AuthRejectedException = AuthRejectedException(HttpStatus.UNAUTHORIZED, "Web handoff is invalid")

    companion object {
        internal val SESSION_TTL: Duration = Duration.ofDays(14)
        private val HANDOFF_TTL = Duration.ofMinutes(1)
        private val VERIFIER_PATTERN = Regex("[A-Za-z0-9._~-]{43,128}")
        private val SHA256_URL_PATTERN = Regex("[A-Za-z0-9_-]{43}")
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()
        private val DECODER = Base64.getUrlDecoder()
    }
}
