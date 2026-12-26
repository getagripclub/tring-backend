package club.getagrip.tring.auth

/**
 * Test double for provider token checks. No network.
 *
 * The token text is `providerUserId|email|nickname`. A blank email or nickname is missing.
 * A token that starts with `invalid` is rejected. A token that starts with `unavailable`
 * fails as if the provider could not be reached.
 */
internal class StubOAuthIdentityVerifier : OAuthIdentityVerifier {
    override fun verify(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
        clientIds: Set<String>,
    ): OAuthIdentity {
        val token = request.token.trim()
        if (token.isEmpty() || token.startsWith("invalid")) {
            throw OAuthTokenRejectedException()
        }
        if (token.startsWith("unavailable")) {
            throw OAuthProviderUnavailableException("stub")
        }
        val parts = token.split('|', limit = 3)
        val subject = oauthSubject(parts[0]) ?: throw OAuthTokenRejectedException()
        val email = parts.getOrNull(1)?.trim()?.ifEmpty { null }
        val nickname = parts.getOrNull(2)?.trim()?.ifEmpty { null }
        return OAuthIdentity(providerUserId = subject, email = email, nickname = nickname)
    }
}
