package club.getagrip.dday.holiday

import java.nio.charset.StandardCharsets
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

fun interface KasiHolidayApi {
    fun fetchRestDeInfo(year: Int, month: Int?, pageNo: Int): String
}

@Component
@ConditionalOnProperty(
    prefix = "dday.holidays",
    name = ["http-client"],
    havingValue = "true",
    matchIfMissing = true,
)
class KasiHolidayClient(
    private val restClient: RestClient,
    private val properties: HolidayProperties,
) : KasiHolidayApi {
    override fun fetchRestDeInfo(year: Int, month: Int?, pageNo: Int): String {
        val uri = KasiUris.restDeInfoUri(
            baseUrl = properties.baseUrl,
            serviceKey = properties.serviceKey,
            year = year,
            month = month,
            pageNo = pageNo,
            numOfRows = properties.numOfRows.coerceAtLeast(1),
        )
        try {
            // The URI is already encoded. Passing it as a URI avoids a second
            // encoding of serviceKey, which data.go.kr rejects as error 30.
            val bytes = restClient.get()
                .uri(uri)
                .retrieve()
                .body(ByteArray::class.java)
                ?: throw KasiApiException("Empty response from the KASI holiday API")
            return bytes.toString(StandardCharsets.UTF_8)
        } catch (ex: RestClientResponseException) {
            val body = ex.responseBodyAsByteArray.toString(StandardCharsets.UTF_8)
            if (body.trim().removePrefix("\uFEFF").startsWith("<")) {
                throw KasiApiException(KasiXmlErrors.describe(body))
            }
            throw KasiApiException(
                "KASI holiday API HTTP ${ex.statusCode.value()}: ${body.trim().take(300)}",
            )
        } catch (ex: RestClientException) {
            throw KasiApiException("KASI holiday API request failed (${ex.javaClass.simpleName})")
        }
    }
}
