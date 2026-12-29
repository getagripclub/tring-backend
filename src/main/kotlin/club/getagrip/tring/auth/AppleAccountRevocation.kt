package club.getagrip.tring.auth

import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper

/**
 * The authorization code is single-use. Verify its exchanged identity before revoking
 * to avoid revoking a different user's Apple authorization.
 */
class AppleAccountRevocation(
    private val http: RestClient,
    private val properties: OAuthProperties,
    private val identities: IdTokenVerifier,
    private val credentials: AppleRevocationCredentials =
        AppleRevocationCredentials(
            properties.appleRevocationClientId,
            properties.appleRevocationClientSecret,
        ),
) {
    private val mapper = JsonMapper.builder().build()

    fun revoke(
        subject: String,
        code: String,
    ) {
        val clientId = credentials.clientId.trim()
        val secret = credentials.clientSecret.trim()
        if (clientId !in properties.clientIds(OAuthProvider.APPLE) || secret.isBlank()) {
            throw AppleRevocationUnavailableException()
        }
        val response =
            try {
                http
                    .post()
                    .uri("https://appleid.apple.com/auth/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(
                        form(clientId, secret).also {
                            it.add("grant_type", "authorization_code")
                            it.add("code", code)
                        },
                    ).retrieve()
                    .body(String::class.java)
                    ?: throw AppleRevocationUnavailableException()
            } catch (ex: RestClientResponseException) {
                // An invalid/consumed grant requires a new sign-in; do not expose Apple's response.
                val error = runCatching { mapper.readTree(ex.responseBodyAsString).path("error").asString() }.getOrNull()
                if (error == "invalid_grant") throw InvalidOAuthTokenException()
                throw AppleRevocationUnavailableException()
            } catch (_: RestClientException) {
                throw AppleRevocationUnavailableException()
            }
        val result = runCatching { mapper.readTree(response) }.getOrElse { throw AppleRevocationUnavailableException() }
        val idToken =
            result.path("id_token").asString().takeIf { it.isNotBlank() }
                ?: throw AppleRevocationUnavailableException()
        val refreshToken =
            result.path("refresh_token").asString().takeIf { it.isNotBlank() }
                ?: throw AppleRevocationUnavailableException()
        val exchanged =
            try {
                identities.verify(OAuthProvider.APPLE, idToken, setOf(clientId), nonce = null)
            } catch (_: OAuthTokenRejectedException) {
                throw InvalidOAuthTokenException()
            } catch (_: OAuthProviderUnavailableException) {
                throw AppleRevocationUnavailableException()
            }
        if (oauthSubject(exchanged.providerUserId) != subject) throw InvalidOAuthTokenException()
        try {
            http
                .post()
                .uri("https://appleid.apple.com/auth/revoke")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(
                    form(clientId, secret).also {
                        it.add("token", refreshToken)
                        it.add("token_type_hint", "refresh_token")
                    },
                ).retrieve()
                .toBodilessEntity()
        } catch (_: RestClientException) {
            throw AppleRevocationUnavailableException()
        }
    }

    private fun form(
        clientId: String,
        secret: String,
    ): LinkedMultiValueMap<String, String> =
        LinkedMultiValueMap<String, String>().also {
            it.add("client_id", clientId)
            it.add("client_secret", secret)
        }
}
