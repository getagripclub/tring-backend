package club.getagrip.tring.auth

import org.springframework.core.env.Environment
import org.springframework.http.HttpHeaders
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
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
    private val appId: String,
) {
    private val mapper = JsonMapper.builder().build()

    fun prepare(
        subject: String,
        token: String,
    ): PreparedOAuthRevocation {
        val expectedApp = appId.trim().toLongOrNull()?.takeIf { it > 0 } ?: return manualRevocation()
        val info =
            try {
                val body =
                    http
                        .get()
                        .uri("https://kapi.kakao.com/v1/user/access_token_info")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
                        .retrieve()
                        .body(String::class.java) ?: return manualRevocation()
                mapper.readTree(body)
            } catch (_: RestClientException) {
                return manualRevocation()
            } catch (_: JacksonException) {
                return manualRevocation()
            }
        val actualApp = info.path("app_id").positiveLong() ?: return manualRevocation()
        if (actualApp != expectedApp) throw InvalidOAuthTokenException()
        val actualSubject = info.path("id").positiveLong()?.toString() ?: return manualRevocation()
        if (actualSubject != subject) throw InvalidOAuthTokenException()
        if (info.path("expires_in").positiveLong() == null) return manualRevocation()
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
                if (id == subject) OAuthRevocationStatus.REVOKED else OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            } catch (_: RestClientException) {
                OAuthRevocationStatus.MANUAL_ACTION_REQUIRED
            } catch (_: JacksonException) {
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
