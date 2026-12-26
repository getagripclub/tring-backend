package club.getagrip.tring.holiday

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object KasiUris {
    /**
     * data.go.kr keys are copied either already encoded (`%2B`, `%3D`) or decoded
     * (`+`, `=`). Decode a single layer when `%` is present, then encode once.
     * Encoding an already encoded key again is API error 30.
     */
    fun normalizeServiceKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || '%' !in trimmed) {
            return trimmed
        }
        return try {
            URLDecoder.decode(trimmed, StandardCharsets.UTF_8)
        } catch (ex: IllegalArgumentException) {
            throw KasiApiException(
                "DATA_GO_KR_SERVICE_KEY contains an invalid percent-encoding",
                ex,
            )
        }
    }

    fun restDeInfoUri(
        baseUrl: String,
        serviceKey: String,
        year: Int,
        month: Int?,
        pageNo: Int,
        numOfRows: Int,
    ): URI =
        operationUri(
            operation = KasiOperation.REST,
            baseUrl = baseUrl,
            serviceKey = serviceKey,
            year = year,
            month = month,
            pageNo = pageNo,
            numOfRows = numOfRows,
        )

    fun operationUri(
        operation: KasiOperation,
        baseUrl: String,
        serviceKey: String,
        year: Int,
        month: Int?,
        pageNo: Int,
        numOfRows: Int,
    ): URI {
        val encodedKey = encodeQueryComponent(normalizeServiceKey(serviceKey))
        val query =
            buildString {
                append("serviceKey=").append(encodedKey)
                append("&solYear=").append(year)
                if (month != null) {
                    append("&solMonth=").append(month.toString().padStart(2, '0'))
                }
                append("&numOfRows=").append(numOfRows)
                append("&pageNo=").append(pageNo)
                append("&_type=json")
            }
        val base = baseUrl.trim().trimEnd('/')
        return URI.create("$base/${operation.path}?$query")
    }

    private fun encodeQueryComponent(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}
