package club.getagrip.dday.holiday

import club.getagrip.dday.holiday.client.KasiOperation
import club.getagrip.dday.holiday.client.KasiUris
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URI

class KasiUrisTest {
    @Test
    fun `encoded and decoded service keys produce the same query`() {
        val encoded = "abc%2Bdef%2Fghi%3D"
        val decoded = "abc+def/ghi="

        val fromEncoded = uri(encoded, month = 9)
        val fromDecoded = uri(decoded, month = 9)

        assertThat(fromEncoded.rawQuery).isEqualTo(fromDecoded.rawQuery)
        assertThat(fromEncoded.rawQuery).isEqualTo(
            "serviceKey=abc%2Bdef%2Fghi%3D&solYear=2026&solMonth=09&numOfRows=100&pageNo=1&_type=json",
        )
        assertThat(fromEncoded.rawQuery).doesNotContain("%252")
    }

    @Test
    fun `national holidays and anniversaries share the query and use their own paths`() {
        val rest =
            KasiUris.operationUri(
                operation = KasiOperation.REST,
                baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService",
                serviceKey = "plainKey",
                year = 2026,
                month = null,
                pageNo = 1,
                numOfRows = 100,
            )
        val national =
            KasiUris.operationUri(
                operation = KasiOperation.NATIONAL,
                baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService/",
                serviceKey = "plainKey",
                year = 2026,
                month = null,
                pageNo = 1,
                numOfRows = 100,
            )
        val anniversary =
            KasiUris.operationUri(
                operation = KasiOperation.ANNIVERSARY,
                baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService",
                serviceKey = "plainKey",
                year = 2026,
                month = 4,
                pageNo = 2,
                numOfRows = 100,
            )

        assertThat(rest.rawPath).endsWith("/getRestDeInfo")
        assertThat(national.rawPath).endsWith("/getHoliDeInfo")
        assertThat(national.rawQuery).isEqualTo(rest.rawQuery)
        assertThat(anniversary.rawPath).endsWith("/getAnniversaryInfo")
        assertThat(anniversary.rawQuery).isEqualTo(
            "serviceKey=plainKey&solYear=2026&solMonth=04&numOfRows=100&pageNo=2&_type=json",
        )
    }

    @Test
    fun `plain key is encoded once and month can be omitted`() {
        val uri = uri("plainKey", month = null)

        assertThat(uri.rawQuery).isEqualTo(
            "serviceKey=plainKey&solYear=2026&numOfRows=100&pageNo=1&_type=json",
        )
        assertThat(uri.rawQuery).doesNotContain("solMonth")
    }

    private fun uri(
        serviceKey: String,
        month: Int?,
    ): URI =
        KasiUris.restDeInfoUri(
            baseUrl = "https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService/",
            serviceKey = serviceKey,
            year = 2026,
            month = month,
            pageNo = 1,
            numOfRows = 100,
        )
}
