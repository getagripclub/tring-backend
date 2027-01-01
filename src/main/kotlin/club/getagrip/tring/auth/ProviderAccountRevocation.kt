package club.getagrip.tring.auth

import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import org.springframework.core.env.Environment
import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

enum class OAuthRevocationStatus(
    val headerValue: String,
) {
    REVOKED("revoked"),
    NOT_ATTEMPTED("not_attempted"),
    MANUAL_ACTION_REQUIRED("manual_action_required"),
    CLIENT_ACTION_REQUIRED("client_action_required"),
}

/** Carries a transient action only, never persists a provider credential. */
fun interface PreparedOAuthRevocation {
    fun complete(): OAuthRevocationStatus
}

internal fun manualRevocation() = PreparedOAuthRevocation { OAuthRevocationStatus.MANUAL_ACTION_REQUIRED }

class ProviderAccountRevocation(
    private val apple: AppleAccountRevocation,
    private val kakao: KakaoAccountRevocation,
) {
    fun prepare(
        account: StoredSocialAccount,
        request: AccountDeletionRequest,
    ): PreparedOAuthRevocation =
        when (OAuthProvider.fromPath(account.provider) ?: throw InvalidOAuthTokenException()) {
            OAuthProvider.APPLE -> apple.prepare(account.providerUserId, request.appleAuthorizationCode)

            OAuthProvider.KAKAO -> kakao.prepare(account.providerUserId, request.token.trim())

            OAuthProvider.NAVER -> PreparedOAuthRevocation { OAuthRevocationStatus.NOT_ATTEMPTED }

            // An ID token authenticates the user but is not an OAuth grant that the backend can revoke.
            OAuthProvider.GOOGLE -> PreparedOAuthRevocation { OAuthRevocationStatus.CLIENT_ACTION_REQUIRED }
        }
}

class KakaoAccountRevocation(
    private val http: RestClient,
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    private val mapper = JsonMapper.builder().build()

    fun prepare(
        subject: String,
        token: String,
    ): PreparedOAuthRevocation {
        // The same request token already passed app, subject and expiry checks
        // in OAuthProfileClient; do not issue a second token-info request.
        return PreparedOAuthRevocation {
            try {
                val response =
                    http
                        .post()
                        .uri("https://kapi.kakao.com/v1/user/unlink")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java)
                val id =
                    response?.let {
                        mapper
                            .readTree(it)
                            .path("id")
                            .positiveLong()
                            ?.toString()
                    }
                if (id == subject) {
                    moduleStatus?.observe(ModuleId.KAKAO_REVOCATION, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                    OAuthRevocationStatus.REVOKED
                } else {
                    if (id == null) moduleStatus?.observe(ModuleId.KAKAO_REVOCATION, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
                    OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
                }
            } catch (ex: RestClientException) {
                if (ex !is RestClientResponseException || ex.statusCode.is5xxServerError || ex.statusCode.value() == 429) {
                    moduleStatus?.observe(ModuleId.KAKAO_REVOCATION, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
                }
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            } catch (_: JacksonException) {
                moduleStatus?.observe(ModuleId.KAKAO_REVOCATION, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            }
        }
    }

    private fun JsonNode.positiveLong(): Long? =
        if (isNumber && !isFloatingPointNumber) asString().toLongOrNull()?.takeIf { it > 0 } else null
}

internal fun oauthSetting(
    environment: Environment,
    property: String,
    boundValue: String,
    alias: String,
): String =
    environment.getProperty("tring.auth.oauth.$property")
        ?: boundValue.ifBlank { environment.getProperty(alias).orEmpty() }
