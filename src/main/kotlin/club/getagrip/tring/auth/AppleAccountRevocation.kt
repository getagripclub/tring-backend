package club.getagrip.tring.auth

import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * The code exchange verifies the same Apple identity before deletion. Only the
 * transient refresh token can revoke the grant, and only after the local commit.
 */
class AppleAccountRevocation(
    private val http: RestClient,
    private val properties: OAuthProperties,
    private val identities: IdTokenVerifier,
    private val credentials: AppleRevocationCredentials =
        AppleRevocationCredentials(properties.appleRevocationClientId, properties.appleRevocationClientSecret),
    private val clock: Clock = Clock.systemUTC(),
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    private val mapper = JsonMapper.builder().build()

    fun prepare(
        subject: String,
        rawCode: String?,
    ): PreparedOAuthRevocation {
        val code =
            rawCode?.trim()?.takeIf { it.isNotEmpty() && it.none { ch -> ch.isISOControl() || ch.isWhitespace() } }
                ?: return manualRevocation()
        val clientId = credentials.clientId.trim()
        if (clientId !in properties.clientIds(OAuthProvider.APPLE)) return manualRevocation()
        val secret = credentials.secretAt(clock.instant()) ?: return manualRevocation()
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
                    .body(String::class.java) ?: return providerFailure()
            } catch (ex: RestClientException) {
                observeFailure(ex)
                // A consumed grant, missing code or provider outage cannot permanently block
                // local deletion after the separate ID-token verification succeeded.
                return manualRevocation()
            }
        val result = runCatching { mapper.readTree(response) }.getOrElse { return providerFailure() }
        val idToken = result.path("id_token").asString().takeIf { it.isNotBlank() } ?: return providerFailure()
        val exchanged =
            try {
                identities.verify(OAuthProvider.APPLE, idToken, setOf(clientId), nonce = null)
            } catch (_: OAuthTokenRejectedException) {
                throw InvalidOAuthTokenException()
            } catch (_: OAuthProviderUnavailableException) {
                return providerFailure()
            }
        if (oauthSubject(exchanged.providerUserId) != subject) throw InvalidOAuthTokenException()
        val refreshToken = result.path("refresh_token").asString().takeIf { it.isNotBlank() }
        val token = refreshToken ?: result.path("access_token").asString().takeIf { it.isNotBlank() } ?: return providerFailure()
        val tokenType = if (refreshToken != null) "refresh_token" else "access_token"
        return PreparedOAuthRevocation {
            val currentSecret =
                credentials.secretAt(clock.instant()) ?: return@PreparedOAuthRevocation OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            try {
                val result =
                    http
                        .post()
                        .uri("https://appleid.apple.com/auth/revoke")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(
                            form(clientId, currentSecret).also {
                                it.add("token", token)
                                it.add("token_type_hint", tokenType)
                            },
                        ).retrieve()
                        .toBodilessEntity()
                if (result.statusCode.value() == 200) {
                    moduleStatus?.observe(ModuleId.APPLE_REVOCATION, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                    OAuthRevocationStatus.REVOKED
                } else {
                    recordProviderFailure()
                    OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
                }
            } catch (ex: RestClientException) {
                observeFailure(ex)
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            }
        }
    }

    private fun providerFailure(): PreparedOAuthRevocation {
        recordProviderFailure()
        return manualRevocation()
    }

    private fun recordProviderFailure() {
        moduleStatus?.observe(ModuleId.APPLE_REVOCATION, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
    }

    private fun observeFailure(ex: RestClientException) {
        if (ex !is RestClientResponseException || ex.statusCode.is5xxServerError || ex.statusCode.value() == 429) {
            recordProviderFailure()
        } else if (ex.statusCode.value() in setOf(401, 403)) {
            moduleStatus?.observe(ModuleId.APPLE_REVOCATION, RuntimeState.DOWN, RuntimeReason.AUTHORIZATION_FAILED)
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
