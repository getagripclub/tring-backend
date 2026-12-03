package club.getagrip.dday.auth.service

import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

internal object JwtSigningKeys {
    const val MIN_BYTES = 32
    private const val ALGORITHM = "HmacSHA256"

    fun resolve(
        environment: Environment,
        configured: String,
    ): SecretKey {
        val secret = configured.trim()
        if (secret.isEmpty()) {
            if (environment.acceptsProfiles(Profiles.of("prod"))) {
                throw IllegalStateException(
                    "JWT_SECRET is required when the prod profile is active",
                )
            }
            val bytes = ByteArray(MIN_BYTES)
            SecureRandom().nextBytes(bytes)
            log.warn(
                "JWT_SECRET is not set; using an ephemeral signing key. " +
                    "Access tokens will not survive a restart. " +
                    "Set JWT_SECRET to at least $MIN_BYTES bytes. " +
                    "The prod profile refuses to start without JWT_SECRET.",
            )
            return SecretKeySpec(bytes, ALGORITHM)
        }
        val bytes = secret.toByteArray(Charsets.UTF_8)
        if (bytes.size < MIN_BYTES) {
            throw IllegalStateException("JWT_SECRET must be at least $MIN_BYTES bytes")
        }
        return SecretKeySpec(bytes, ALGORITHM)
    }

    private val log = LoggerFactory.getLogger(JwtSigningKeys::class.java)
}
