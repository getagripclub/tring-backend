package club.getagrip.tring.auth

import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient

internal fun oauthLoginJson(
    subject: String,
    email: String? = null,
    nickname: String? = null,
    nonce: String? = null,
    name: String? = null,
): String {
    val token = listOf(subject, email.orEmpty(), nickname.orEmpty()).joinToString("|")
    val fields = mutableListOf("\"token\":\"${jsonEscape(token)}\"")
    if (nonce != null) {
        fields += "\"nonce\":\"${jsonEscape(nonce)}\""
    }
    if (name != null) {
        fields += "\"name\":\"${jsonEscape(name)}\""
    }
    return "{${fields.joinToString(",")}}"
}

private fun jsonEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

internal data class HttpResult(
    val status: Int,
    val body: String,
    val setCookie: String?,
    val wwwAuthenticate: String?,
    val oauthRevocationStatus: String? = null,
    val cacheControl: String? = null,
)

internal class AuthHttp(
    port: Int,
) {
    private val http = RestClient.builder().baseUrl("http://127.0.0.1:$port").build()

    fun get(
        path: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.GET, path, null, token)

    fun getAuthorized(
        path: String,
        authorization: String,
    ): HttpResult = exchange(HttpMethod.GET, path, null, null, authorization)

    fun post(
        path: String,
        json: String? = null,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.POST, path, json, token)

    fun put(
        path: String,
        json: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.PUT, path, json, token)

    fun patch(
        path: String,
        json: String? = null,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.PATCH, path, json, token)

    fun delete(
        path: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.DELETE, path, null, token)

    fun deleteJson(
        path: String,
        json: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.DELETE, path, json, token)

    private fun exchange(
        method: HttpMethod,
        path: String,
        json: String?,
        token: String?,
        authorization: String? = null,
    ): HttpResult {
        val request =
            http
                .method(method)
                .uri(path)
                .headers { headers ->
                    if (json != null) {
                        headers.contentType = MediaType.APPLICATION_JSON
                    }
                    if (authorization != null) {
                        headers.set("Authorization", authorization)
                    } else if (token != null) {
                        headers.set("Authorization", "Bearer $token")
                    }
                }
        val specified = if (json != null) request.body(json) else request
        return specified.exchange { _, response ->
            HttpResult(
                status = response.statusCode.value(),
                body = response.bodyTo(String::class.java) ?: "",
                setCookie = response.headers.getFirst("Set-Cookie"),
                wwwAuthenticate = response.headers.getFirst("WWW-Authenticate"),
                oauthRevocationStatus = response.headers.getFirst("X-OAuth-Revocation-Status"),
                cacheControl = response.headers.getFirst("Cache-Control"),
            )
        }
    }
}
