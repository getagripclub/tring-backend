package club.getagrip.tring.holiday

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class KasiHolidayParserTest {
    private val parser = KasiHolidayParser(JsonMapper.builder().build())

    @Test
    fun `empty items string is an empty page`() {
        val page = parser.parse(fixture("empty-items.json"))

        assertThat(page.items).isEmpty()
        assertThat(page.totalCount).isZero()
        assertThat(page.pageNo).isEqualTo(1)
        assertThat(page.numOfRows).isEqualTo(100)
    }

    @Test
    fun `live sample with a one-element item array is one holiday`() {
        val page = parser.parse(fixture("one-item-array.json"))

        assertThat(page.totalCount).isEqualTo(1)
        assertThat(page.items).containsExactly(
            KoreanHoliday(
                locdate = 20260924,
                seq = 1,
                dateName = "추석",
                isHoliday = true,
                dateKind = "01",
            ),
        )
    }

    @Test
    fun `single item object is one holiday`() {
        val page = parser.parse(fixture("single-item.json"))

        assertThat(page.totalCount).isEqualTo(1)
        assertThat(page.items).containsExactly(
            KoreanHoliday(
                locdate = 20260924,
                seq = 1,
                dateName = "추석",
                isHoliday = true,
                dateKind = "01",
            ),
        )
    }

    @Test
    fun `item array keeps every row including non-holidays`() {
        val page = parser.parse(fixture("multiple-items.json"))

        assertThat(page.totalCount).isEqualTo(2)
        assertThat(page.items).containsExactly(
            KoreanHoliday(
                locdate = 20260301,
                seq = 1,
                dateName = "삼일절",
                isHoliday = true,
                dateKind = "01",
            ),
            KoreanHoliday(
                locdate = 20260302,
                seq = 1,
                dateName = "대체공휴일",
                isHoliday = false,
                dateKind = "01",
            ),
        )
    }

    @Test
    fun `xml error is reported instead of failing json parse`() {
        assertThatThrownBy { parser.parse(fixture("error.xml")) }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("30")
            .hasMessageContaining("등록되지 않은 서비스키")
            .hasMessageNotContaining("not JSON")
    }

    @Test
    fun `json service key error envelope is an api error`() {
        assertThatThrownBy { parser.parse(fixture("service-key-error.json")) }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("30")
            .hasMessageContaining("등록되지 않은 서비스키")
            .hasMessageContaining("KASI API error")
    }

    @Test
    fun `json result code other than success is an error`() {
        assertThatThrownBy { parser.parse(fixture("error-result.json")) }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("30")
            .hasMessageContaining("등록되지 않은 서비스키")
    }

    @Test
    fun `external error messages never echo credentials or raw bodies`() {
        val marker = "synthetic-private-service-key"
        for (body in listOf(
            """{"response":{"header":{"resultCode":"30","resultMsg":"$marker"}}}""",
            """<OpenAPI_ServiceResponse><returnReasonCode>30</returnReasonCode><returnAuthMsg>$marker</returnAuthMsg></OpenAPI_ServiceResponse>""",
            "<$marker",
        )) {
            assertThatThrownBy { parser.parse(body) }.isInstanceOf(KasiApiException::class.java).hasMessageNotContaining(marker)
        }
    }

    @Test
    fun `no-data result code is an empty page`() {
        val body =
            """
            {"response":{"header":{"resultCode":"03","resultMsg":"NODATA_ERROR"},"body":{}}}
            """.trimIndent()

        val page = parser.parse(body)

        assertThat(page.items).isEmpty()
        assertThat(page.totalCount).isZero()
    }

    @Test
    fun `locdate and seq may be strings`() {
        val body =
            """
            {
              "response": {
                "header": {"resultCode": "00", "resultMsg": "NORMAL SERVICE."},
                "body": {
                  "items": {
                    "item": {
                      "dateKind": "01",
                      "dateName": "신정",
                      "isHoliday": "Y",
                      "locdate": "20260101",
                      "seq": "1"
                    }
                  },
                  "numOfRows": 100,
                  "pageNo": 1,
                  "totalCount": 1
                }
              }
            }
            """.trimIndent()

        assertThat(parser.parse(body).items).containsExactly(
            KoreanHoliday(20260101, 1, "신정", true, "01"),
        )
    }

    @Test
    fun `non json text is a kasi error`() {
        assertThatThrownBy { parser.parse("not-json") }
            .isInstanceOf(KasiApiException::class.java)
            .hasMessageContaining("not JSON")
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/fixtures/kasi/$name")) {
            "Missing fixture $name"
        }.readText()
}
