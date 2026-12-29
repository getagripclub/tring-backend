package club.getagrip.tring.auth

import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

class OAuthProfileClient(
    private val restClient: RestClient,
    private val kakaoAppId: String = "",
) {
    private val mapper = JsonMapper.builder().build()

    fun fetch(
        provider: OAuthProvider,
        accessToken: String,
    ): OAuthIdentity =
        when (provider) {
            OAuthProvider.KAKAO -> fetchKakao(accessToken)
            OAuthProvider.NAVER -> parseNaver(read(get(NAVER_USER_URL, accessToken)))
            OAuthProvider.GOOGLE, OAuthProvider.APPLE -> throw OAuthTokenRejectedException()
        }

    private fun fetchKakao(accessToken: String): OAuthIdentity {
        val expectedApp =
            kakaoAppId.trim().toLongOrNull()?.takeIf { it > 0 }
                ?: throw OAuthProviderUnavailableException("Kakao application ID is not configured")
        val info = read(get(KAKAO_TOKEN_INFO_URL, accessToken))
        val actualApp =
            info.path("app_id").integer()
                ?: throw OAuthProviderUnavailableException("Kakao token information was invalid")
        if (actualApp != expectedApp) throw OAuthTokenRejectedException()
        val member =
            info
                .path("id")
                .integer()
                ?.takeIf { it > 0 }
                ?.toString()
                ?: throw OAuthProviderUnavailableException("Kakao token information was invalid")
        val expiresIn =
            info.path("expires_in").integer()
                ?: throw OAuthProviderUnavailableException("Kakao token information was invalid")
        if (expiresIn <= 0) throw OAuthTokenRejectedException()
        val identity = parseKakao(read(get(KAKAO_USER_URL, accessToken)))
        if (identity.providerUserId != member) throw OAuthTokenRejectedException()
        return identity
    }

    private fun JsonNode.integer(): Long? = if (isNumber && !isFloatingPointNumber) asString().toLongOrNull() else null

    private fun get(
        url: String,
        accessToken: String,
    ): String =
        try {
            restClient
                .get()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .retrieve()
                .body(String::class.java)
                ?: throw OAuthProviderUnavailableException("Provider response was empty")
        } catch (ex: RestClientResponseException) {
            // Kakao documents internal errors as HTTP 400 with its code -1.
            if (url.startsWith("https://kapi.kakao.com/") && ex.statusCode.value() == 400 &&
                runCatching { mapper.readTree(ex.responseBodyAsString).path("code").integer() }.getOrNull() == -1L
            ) {
                throw OAuthProviderUnavailableException("Kakao request temporarily unavailable")
            }
            if (ex.statusCode.value() == 400 || ex.statusCode.value() == 401 || ex.statusCode.value() == 403) {
                throw OAuthTokenRejectedException()
            }
            throw OAuthProviderUnavailableException("Provider request failed (${ex.statusCode.value()})")
        } catch (ex: OAuthProviderUnavailableException) {
            throw ex
        } catch (ex: OAuthTokenRejectedException) {
            throw ex
        } catch (ex: RestClientException) {
            throw OAuthProviderUnavailableException("Provider request failed (${ex.javaClass.simpleName})")
        }

    private fun read(body: String): JsonNode =
        try {
            mapper.readTree(body)
        } catch (_: JacksonException) {
            throw OAuthProviderUnavailableException("Provider response was not JSON")
        }

    private fun parseKakao(root: JsonNode): OAuthIdentity {
        val account = root.path("kakao_account")
        val email =
            if (account.flag("is_email_valid") == false || account.flag("is_email_verified") == false) {
                null
            } else {
                account.path("email").text()
            }
        val nickname = account.path("profile").path("nickname").text() ?: root.path("properties").path("nickname").text()
        return OAuthIdentity(
            providerUserId = root.path("id").identifier() ?: throw OAuthTokenRejectedException(),
            email = email,
            nickname = nickname,
        )
    }

    private fun parseNaver(root: JsonNode): OAuthIdentity {
        val resultCode = root.path("resultcode").text()
        if (resultCode != "00") {
            throw OAuthTokenRejectedException()
        }
        val response = root.path("response")
        return OAuthIdentity(
            providerUserId = response.path("id").identifier() ?: throw OAuthTokenRejectedException(),
            email = response.path("email").text(),
            nickname = response.path("nickname").text() ?: response.path("name").text(),
        )
    }

    private fun JsonNode.text(): String? {
        if (isMissingNode || isNull || !isString) {
            return null
        }
        return asString().trim().ifEmpty { null }
    }

    private fun JsonNode.identifier(): String? {
        if (isMissingNode || isNull) {
            return null
        }
        val text =
            when {
                isString -> asString().trim()
                isNumber && !isFloatingPointNumber -> asString().trim()
                else -> return null
            }
        return oauthSubject(text)
    }

    private fun JsonNode.flag(name: String): Boolean? {
        val node = path(name)
        if (node.isMissingNode || node.isNull || !node.isBoolean) {
            return null
        }
        return node.asBoolean()
    }

    private companion object {
        const val KAKAO_TOKEN_INFO_URL = "https://kapi.kakao.com/v1/user/access_token_info"
        const val KAKAO_USER_URL = "https://kapi.kakao.com/v2/user/me"
        const val NAVER_USER_URL = "https://openapi.naver.com/v1/nid/me"
    }
}
