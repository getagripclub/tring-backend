package club.getagrip.dday.auth

import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient

internal data class HttpResult(
    val status: Int,
    val body: String,
    val setCookie: String?,
    val wwwAuthenticate: String?,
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
        json: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.PATCH, path, json, token)

    fun delete(
        path: String,
        token: String? = null,
    ): HttpResult = exchange(HttpMethod.DELETE, path, null, token)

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
            )
        }
    }
}
