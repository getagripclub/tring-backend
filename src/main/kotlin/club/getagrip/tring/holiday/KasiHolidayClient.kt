package club.getagrip.tring.holiday

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.nio.charset.StandardCharsets

fun interface KasiHolidayApi {
    fun fetch(
        operation: KasiOperation,
        year: Int,
        month: Int?,
        pageNo: Int,
    ): String
}

fun KasiHolidayApi.fetchRestDeInfo(
    year: Int,
    month: Int?,
    pageNo: Int,
): String = fetch(KasiOperation.REST, year, month, pageNo)

@Component
@ConditionalOnProperty(
    prefix = "tring.holidays",
    name = ["http-client"],
    havingValue = "true",
    matchIfMissing = true,
)
class KasiHolidayClient(
    private val restClient: RestClient,
    private val properties: HolidayProperties,
    private val parser: KasiHolidayParser,
    private val retry: KasiRequestRetry,
) : KasiHolidayApi {
    override fun fetch(
        operation: KasiOperation,
        year: Int,
        month: Int?,
        pageNo: Int,
    ): String = retry.run { fetchOnce(operation, year, month, pageNo) }

    private fun fetchOnce(
        operation: KasiOperation,
        year: Int,
        month: Int?,
        pageNo: Int,
    ): String {
        val uri =
            KasiUris.operationUri(
                operation = operation,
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
            val bytes =
                restClient
                    .get()
                    .uri(uri)
                    .retrieve()
                    .body(ByteArray::class.java)
                    ?: throw KasiApiException("Empty response from the KASI holiday API")
            return bytes.toString(StandardCharsets.UTF_8)
        } catch (ex: RestClientResponseException) {
            throw httpFailure(ex.statusCode.value(), ex.responseBodyAsByteArray.toString(StandardCharsets.UTF_8))
        } catch (ex: RestClientException) {
            throw KasiApiException(
                "KASI holiday API request failed (${ex.javaClass.simpleName})",
                retryable = true,
            )
        }
    }

    private fun httpFailure(
        status: Int,
        body: String,
    ): KasiApiException {
        val trimmed = body.trim().removePrefix("\uFEFF")
        if (trimmed.startsWith("<") || trimmed.startsWith("{")) {
            try {
                parser.parse(trimmed)
            } catch (ex: KasiApiException) {
                val recognized =
                    ex.message?.startsWith("KASI API error") == true ||
                        ex.message?.contains("XML instead of JSON") == true
                if (recognized) {
                    return KasiApiException(ex.message ?: "KASI API error", retryable = false)
                }
            }
        }
        return KasiApiException(
            "KASI holiday API HTTP $status: ${trimmed.take(300)}",
            retryable = status in 500..599,
        )
    }
}
