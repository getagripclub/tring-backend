package club.getagrip.tring.auth

class RemoteOAuthIdentityVerifier(
    private val idTokens: IdTokenVerifier,
    private val profiles: OAuthProfileClient,
) : OAuthIdentityVerifier {
    override fun verify(
        provider: OAuthProvider,
        request: OAuthLoginRequest,
        clientIds: Set<String>,
    ): OAuthIdentity {
        val token = normalizeToken(request.token)
        return when (provider) {
            OAuthProvider.GOOGLE -> idTokens.verify(provider, token, clientIds, nonce = null)
            OAuthProvider.APPLE -> idTokens.verify(provider, token, clientIds, nonce = normalizeNonce(request.nonce))
            OAuthProvider.KAKAO, OAuthProvider.NAVER -> profiles.fetch(provider, token)
        }
    }

    private fun normalizeToken(token: String): String {
        val value = token.trim()
        if (
            value.isEmpty() ||
            value.length > OAUTH_TOKEN_MAX_LENGTH ||
            value.any { it.isISOControl() || it.isWhitespace() }
        ) {
            throw OAuthTokenRejectedException()
        }
        return value
    }

    private fun normalizeNonce(nonce: String?): String? {
        val value = nonce?.trim()?.ifEmpty { null } ?: return null
        if (value.length > OAUTH_NONCE_MAX_LENGTH || value.any { it.isISOControl() }) {
            throw OAuthTokenRejectedException()
        }
        return value
    }
}
