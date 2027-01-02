package club.getagrip.tring.auth

import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import org.springframework.core.env.Environment
import org.springframework.http.MediaType
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI

class GoogleRevocationCredentials(
    val clientId: String,
    val clientSecret: String,
    val redirectUri: String = "",
) {
    override fun toString(): String = "GoogleRevocationCredentials([redacted])"

    internal fun configuration(allowedClients: Set<String>): ConfigurationState =
        when {
            clientId.isBlank() || clientSecret.isBlank() || allowedClients.isEmpty() -> ConfigurationState.MISSING

            clientId !in allowedClients ||
                listOf(clientId, clientSecret).any { it.any { ch -> ch.isISOControl() || ch.isWhitespace() } } ||
                !validRedirectUri() -> ConfigurationState.INVALID

            else -> ConfigurationState.VALID
        }

    private fun validRedirectUri(): Boolean {
        if (redirectUri.isEmpty()) return true // Native server-auth-code flow.
        return runCatching {
            val uri = URI(redirectUri)
            uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.rawFragment == null
        }.getOrDefault(false)
    }

    companion object {
        fun resolve(
            environment: Environment,
            properties: OAuthProperties,
        ) = GoogleRevocationCredentials(
            oauthSetting(
                environment,
                "google-revocation-client-id",
                properties.googleRevocationClientId,
                "OAUTH_GOOGLE_REVOCATION_CLIENT_ID",
            ),
            oauthSetting(
                environment,
                "google-revocation-client-secret",
                properties.googleRevocationClientSecret,
                "OAUTH_GOOGLE_REVOCATION_CLIENT_SECRET",
            ),
            oauthSetting(
                environment,
                "google-revocation-redirect-uri",
                properties.googleRevocationRedirectUri,
                "OAUTH_GOOGLE_REVOCATION_REDIRECT_URI",
            ),
        )
    }
}

/** A code is exchanged for the server's own grant before deletion; only its verified token is revoked after commit. */
class GoogleAccountRevocation(
    private val http: RestClient,
    private val properties: OAuthProperties,
    private val identities: IdTokenVerifier,
    private val credentials: GoogleRevocationCredentials =
        GoogleRevocationCredentials(
            properties.googleRevocationClientId,
            properties.googleRevocationClientSecret,
            properties.googleRevocationRedirectUri,
        ),
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    private val mapper = JsonMapper.builder().build()

    fun prepare(
        subject: String,
        rawCode: String?,
    ): PreparedOAuthRevocation {
        if (rawCode.isNullOrBlank()) return PreparedOAuthRevocation { OAuthRevocationStatus.CLIENT_ACTION_REQUIRED }
        if (rawCode.any { it.isWhitespace() || it.isISOControl() }) return manualRevocation()
        val clientId = credentials.clientId
        if (credentials.configuration(properties.clientIds(OAuthProvider.GOOGLE)) != ConfigurationState.VALID) return manualRevocation()
        val response =
            try {
                http
                    .post()
                    .uri("https://oauth2.googleapis.com/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(
                        LinkedMultiValueMap<String, String>().also {
                            it.add("client_id", clientId)
                            it.add("client_secret", credentials.clientSecret)
                            it.add("grant_type", "authorization_code")
                            it.add("code", rawCode)
                            it.add("redirect_uri", credentials.redirectUri)
                        },
                    ).retrieve()
                    .body(String::class.java) ?: return providerFailure()
            } catch (ex: RestClientException) {
                observeFailure(ex)
                return manualRevocation()
            }
        val result = runCatching { mapper.readTree(response) }.getOrElse { return providerFailure() }
        val idToken = result.path("id_token").credential() ?: return providerFailure()
        val identity =
            try {
                identities.verify(OAuthProvider.GOOGLE, idToken, setOf(clientId), nonce = null, requireExactAudience = true)
            } catch (_: OAuthTokenRejectedException) {
                throw InvalidOAuthTokenException()
            } catch (_: OAuthProviderUnavailableException) {
                return providerFailure()
            }
        if (oauthSubject(identity.providerUserId) != subject) throw InvalidOAuthTokenException()
        val token = result.path("refresh_token").credential() ?: result.path("access_token").credential() ?: return providerFailure()
        return PreparedOAuthRevocation {
            try {
                val response =
                    http
                        .post()
                        .uri("https://oauth2.googleapis.com/revoke")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(LinkedMultiValueMap<String, String>().also { it.add("token", token) })
                        .retrieve()
                        .toBodilessEntity()
                if (response.statusCode.value() == 200) {
                    moduleStatus?.observe(ModuleId.GOOGLE_REVOCATION, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                    OAuthRevocationStatus.REVOKED
                } else {
                    recordFailure(RuntimeReason.PROVIDER_UNAVAILABLE)
                    OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
                }
            } catch (ex: RestClientException) {
                observeFailure(ex)
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            }
        }
    }

    private fun JsonNode.credential(): String? =
        if (isString) asString().takeIf { it.isNotBlank() && it.none { ch -> ch.isWhitespace() || ch.isISOControl() } } else null

    private fun providerFailure(): PreparedOAuthRevocation {
        recordFailure(RuntimeReason.PROVIDER_UNAVAILABLE)
        return manualRevocation()
    }

    private fun recordFailure(reason: RuntimeReason) {
        moduleStatus?.observe(ModuleId.GOOGLE_REVOCATION, RuntimeState.DOWN, reason)
    }

    private fun observeFailure(ex: RestClientException) {
        if (ex !is RestClientResponseException || ex.statusCode.is5xxServerError || ex.statusCode.value() == 429) {
            recordFailure(RuntimeReason.PROVIDER_UNAVAILABLE)
        } else if (ex.statusCode.value() in setOf(401, 403) ||
            (
                ex.statusCode.value() == 400 &&
                    runCatching { mapper.readTree(ex.responseBodyAsString).path("error").asString() }.getOrNull() == "invalid_client"
            )
        ) {
            recordFailure(RuntimeReason.AUTHORIZATION_FAILED)
        }
        // An expired/consumed grant is a per-user failure, not evidence of a provider outage.
    }
}
