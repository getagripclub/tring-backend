package club.getagrip.dday.auth.domain

enum class OAuthProvider(
    val path: String,
    val displayName: String,
    val issuers: Set<String>,
    val jwksUrl: String?,
) {
    GOOGLE(
        path = "google",
        displayName = "Google",
        issuers = setOf("https://accounts.google.com", "accounts.google.com"),
        jwksUrl = "https://www.googleapis.com/oauth2/v3/certs",
    ),
    NAVER(
        path = "naver",
        displayName = "Naver",
        issuers = emptySet(),
        jwksUrl = null,
    ),
    KAKAO(
        path = "kakao",
        displayName = "Kakao",
        issuers = emptySet(),
        jwksUrl = null,
    ),
    APPLE(
        path = "apple",
        displayName = "Apple",
        issuers = setOf("https://appleid.apple.com"),
        jwksUrl = "https://appleid.apple.com/auth/keys",
    ),
    ;

    val usesIdToken: Boolean
        get() = jwksUrl != null

    companion object {
        fun fromPath(value: String): OAuthProvider? = entries.firstOrNull { it.path.equals(value, ignoreCase = true) }
    }
}
