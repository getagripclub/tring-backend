package club.getagrip.tring.auth

import java.util.Locale

data class OAuthIdentity(
    val providerUserId: String,
    val email: String?,
    val nickname: String?,
) {
    override fun toString(): String = "OAuthIdentity([redacted])"
}

class OAuthTokenRejectedException : RuntimeException("OAuth token is invalid")

class OAuthProviderUnavailableException(
    message: String,
) : RuntimeException(message)

fun interface OAuthIdentityVerifier {
    fun verify(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
        clientIds: Set<String>,
    ): OAuthIdentity
}

internal const val OAUTH_TOKEN_MAX_LENGTH = 8192
internal const val OAUTH_SUBJECT_MAX_LENGTH = 255
internal const val OAUTH_NONCE_MAX_LENGTH = 256
internal const val OAUTH_NAME_MAX_LENGTH = 100
internal const val OAUTH_EMAIL_MAX_LENGTH = 320

internal fun oauthEmail(value: String?): String? {
    val normalized = value?.trim()?.lowercase(Locale.ROOT) ?: return null
    if (normalized.isEmpty() || normalized.length > OAUTH_EMAIL_MAX_LENGTH || !EMAIL.matches(normalized)) {
        return null
    }
    return normalized
}

internal fun oauthNickname(value: String?): String? {
    if (value == null) {
        return null
    }
    val cleaned = value.trim().filterNot { it.isISOControl() }
    if (cleaned.isEmpty()) {
        return null
    }
    return cleaned.take(OAUTH_NAME_MAX_LENGTH)
}

internal fun oauthSubject(value: String): String? {
    val subject = value.trim()
    if (subject.isEmpty() || subject.length > OAUTH_SUBJECT_MAX_LENGTH || subject.any { it.isISOControl() }) {
        return null
    }
    return subject
}

private val EMAIL = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
