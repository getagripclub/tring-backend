package club.getagrip.tring.notification
import club.getagrip.tring.dday.DdayRecurrence
import club.getagrip.tring.dday.NotificationCandidate
import club.getagrip.tring.dday.RecurrenceFrequency
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

class PushQueueTest {
    @Test
    fun `scheduler waits for the nearest deadline with bounded reconciliation timeout`() {
        val now = Instant.parse("2027-01-02T00:00:00Z")
        assertThat(nextPushWaitMillis(now.plusMillis(80), now)).isEqualTo(80)
        assertThat(nextPushWaitMillis(now.minusSeconds(1), now)).isEqualTo(1)
        assertThat(nextPushWaitMillis(now.plusSeconds(100), now)).isEqualTo(PUSH_WAKE_FALLBACK_MS)
        assertThat(nextPushWaitMillis(null, now)).isEqualTo(PUSH_WAKE_FALLBACK_MS)
    }

    @Test
    fun `missing or invalid FCM configuration leaves transport unavailable`() {
        val missing =
            FcmPushTransport(
                org.springframework.mock.env
                    .MockEnvironment(),
            )
        assertThat(missing.available).isFalse()
        assertThat(missing.prepare()).isFalse()
        val invalid =
            FcmPushTransport(
                org.springframework.mock.env
                    .MockEnvironment()
                    .withProperty("TRING_FCM_PROJECT_ID", "test-project")
                    .withProperty("GOOGLE_APPLICATION_CREDENTIALS", "nonexistent-credentials.json"),
            )
        assertThat(invalid.available).isFalse()
    }

    @Test
    fun `date only defaults to midnight and custom time never sends early`() {
        val date = LocalDate.of(2027, 1, 2)
        val midnight = date.atStartOfDay(pushZone).toInstant()
        val dateOnly = NotificationCandidate(UUID.randomUUID(), date, null, null)
        assertThat(dateOnly.nextOccurrence(midnight.minusSeconds(1))?.scheduledAt).isEqualTo(midnight)
        assertThat(dateOnly.nextOccurrence(midnight.plusSeconds(1))).isNull()
        assertThat(dateOnly.dueUntil(date, midnight.minusSeconds(1))).isNull()
        assertThat(dateOnly.dueUntil(date, midnight)).isEqualTo(midnight.plusSeconds(900))
        assertThat(dateOnly.dueUntil(date, midnight.plusSeconds(900))).isNull()
        val custom = dateOnly.copy(time = LocalTime.of(9, 30))
        val scheduled = date.atTime(9, 30).atZone(pushZone).toInstant()
        assertThat(custom.nextOccurrence(midnight)?.scheduledAt).isEqualTo(scheduled)
        assertThat(custom.dueUntil(date, scheduled.minusSeconds(1))).isNull()
    }

    @Test
    fun `recurrence next job skips missed occurrences and handles leap century`() {
        val rule = DdayRecurrence(frequency = RecurrenceFrequency.YEARLY, month = 2, dayOfMonth = 29).validated()
        val candidate = NotificationCandidate(UUID.randomUUID(), LocalDate.of(2096, 2, 29), rule, null)
        val after = LocalDate.of(2096, 3, 1).atStartOfDay(pushZone).toInstant()
        assertThat(candidate.nextOccurrence(after)?.date).isEqualTo(LocalDate.of(2104, 2, 29))
        assertThat(candidate.copy(recurrence = rule.copy(endDate = LocalDate.of(2103, 12, 31))).nextOccurrence(after)).isNull()
    }
}
