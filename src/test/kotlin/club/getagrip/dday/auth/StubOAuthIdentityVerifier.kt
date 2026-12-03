package club.getagrip.dday.auth

import club.getagrip.dday.auth.domain.OAuthIdentity
import club.getagrip.dday.auth.domain.OAuthIdentityVerifier
import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.domain.OAuthProviderUnavailableException
import club.getagrip.dday.auth.domain.OAuthTokenRejectedException
import club.getagrip.dday.auth.domain.oauthSubject
import club.getagrip.dday.auth.dto.OAuthLoginRequest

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
