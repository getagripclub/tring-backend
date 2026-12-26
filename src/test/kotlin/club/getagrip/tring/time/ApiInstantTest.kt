package club.getagrip.tring.time

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

@SpringBootTest
class ApiInstantTest(
    @Autowired private val mapper: JsonMapper,
) {
    @Test
    fun `responses use a seoul offset`() {
        val json = mapper.writeValueAsString(InstantProbe(Instant.parse("2026-11-29T23:55:00Z")))
        assertThat(json).isEqualTo("""{"at":"2026-11-30T08:55:00+09:00"}""")
    }

    @Test
    fun `fractional seconds keep the seoul offset and round trip`() {
        val instant = Instant.parse("2026-11-29T23:55:00.123456789Z")
        val json = mapper.writeValueAsString(InstantProbe(instant))
        assertThat(json).isEqualTo("""{"at":"2026-11-30T08:55:00.123456789+09:00"}""")
        assertThat(mapper.readValue(json, InstantProbe::class.java).at).isEqualTo(instant)
    }

    @Test
    fun `z offset and no offset convert to utc`() {
        assertThat(read("2026-11-30T08:55:00Z")).isEqualTo(Instant.parse("2026-11-30T08:55:00Z"))
        assertThat(read("2026-11-30T08:55:00z")).isEqualTo(Instant.parse("2026-11-30T08:55:00Z"))
        assertThat(read("2026-11-30T17:55:00+09:00")).isEqualTo(Instant.parse("2026-11-30T08:55:00Z"))
        assertThat(read("2026-11-30T03:55:00-05:00")).isEqualTo(Instant.parse("2026-11-30T08:55:00Z"))
        assertThat(read("2026-11-30T08:55:00")).isEqualTo(Instant.parse("2026-11-29T23:55:00Z"))
        assertThat(read("2026-11-30T08:55:00.123")).isEqualTo(Instant.parse("2026-11-29T23:55:00.123Z"))
    }

    private fun read(text: String): Instant = mapper.readValue("""{"at":"$text"}""", InstantProbe::class.java).at

    private data class InstantProbe(
        val at: Instant,
    )
}
