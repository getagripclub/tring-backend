package club.getagrip.dday.dday

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class DdayRepeatTest {
    @Test
    fun `monthly recurrence skips missing days and retains original day afterward`() {
        val item = sample("2027-01-31", DdayRepeat.MONTHLY)
        assertThat(item.occurrences(day("2027-02-01"), day("2027-04-30")).map { it.date })
            .containsExactly(day("2027-03-31"))
    }

    @Test
    fun `yearly leap day waits until a leap year`() {
        val item = sample("2024-02-29", DdayRepeat.YEARLY)
        assertThat(item.occurrences(day("2025-01-01"), day("2028-12-31")).map { it.date })
            .containsExactly(day("2028-02-29"))
    }

    @Test
    fun `weekly starts on the chosen weekday and excludes dates before the anchor`() {
        val item = sample("2026-12-21", DdayRepeat.WEEKLY)
        assertThat(item.occurrences(day("2026-12-01"), day("2027-01-06")).map { it.date })
            .containsExactly(day("2026-12-21"), day("2026-12-28"), day("2027-01-04"))
    }

    @Test
    fun `repeating period preserves length and includes earlier starts that overlap the query`() {
        val item = sample("2026-12-31", DdayRepeat.BIWEEKLY).copy(startDate = day("2026-12-29"))
        val result = item.occurrences(day("2027-01-14"), day("2027-01-26"))
        assertThat(result.map { it.startDate to it.date })
            .containsExactly(day("2027-01-12") to day("2027-01-14"), day("2027-01-26") to day("2027-01-28"))
    }

    private fun sample(
        date: String,
        repeat: DdayRepeat,
    ): StoredDday = StoredDday(UUID.randomUUID(), UUID.randomUUID(), "test", day(date), Instant.EPOCH, Instant.EPOCH, repeat = repeat)

    private fun day(value: String): LocalDate = LocalDate.parse(value)
}
