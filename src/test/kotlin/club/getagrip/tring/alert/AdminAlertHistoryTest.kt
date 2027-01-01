package club.getagrip.tring.alert

import club.getagrip.tring.mail.EmailResult
import club.getagrip.tring.mail.EmailService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdminAlertHistoryTest(
    @Autowired private val history: AdminAlertHistory,
    @Autowired private val jdbc: JdbcClient,
    @Autowired private val emailService: EmailService,
) {
    @BeforeEach
    fun clear() {
        awaitStatus(ErrorAlertKind.MAIL_SYSTEM_DISABLED, "DISABLED")
        jdbc.sql("DELETE FROM admin_alert WHERE kind IN ('HTTP_5XX', 'HOLIDAY_SYNC', 'DDAY_NAME_BACKFILL')").update()
    }

    @Test
    fun `persist alert before delivery and track success failure and disabled independently`() {
        val now = 0L
        val messages = LinkedBlockingQueue<Map<String, Any>>()
        val success =
            DiscordErrorAlerts(
                {
                    assertThat(status(ErrorAlertKind.HTTP_5XX)).isEqualTo("PENDING")
                    messages.add(it)
                },
                { now },
                history,
            )
        val failure = DiscordErrorAlerts({ error("synthetic secret failure") }, history = history)
        val disabled = DiscordErrorAlerts(null, history = history)
        try {
            success.notify(ErrorAlertKind.HTTP_5XX)
            success.notify(ErrorAlertKind.HTTP_5XX)
            assertThat(messages.poll(5, TimeUnit.SECONDS)).isNotNull()
            failure.notify(ErrorAlertKind.HOLIDAY_SYNC)
            disabled.notify(ErrorAlertKind.DDAY_NAME_BACKFILL)
            awaitStatus(ErrorAlertKind.HTTP_5XX, "SENT")
            awaitStatus(ErrorAlertKind.HOLIDAY_SYNC, "FAILED")
            awaitStatus(ErrorAlertKind.DDAY_NAME_BACKFILL, "DISABLED")
            assertThat(count()).isEqualTo(3)
            assertThat(
                jdbc
                    .sql(
                        "SELECT count(*) FROM admin_alert WHERE kind IN ('HTTP_5XX', 'HOLIDAY_SYNC', 'DDAY_NAME_BACKFILL') AND occurred_at IS NOT NULL AND finished_at IS NOT NULL",
                    ).query(Long::class.java)
                    .single(),
            ).isEqualTo(3)
            assertThat(
                jdbc
                    .sql(
                        "SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = 'admin_alert'",
                    ).query(String::class.java)
                    .list(),
            ).containsExactlyInAnyOrder("id", "kind", "occurred_at", "delivery_status", "finished_at")
        } finally {
            success.close()
            failure.close()
            disabled.close()
        }
    }

    @Test
    fun `history failure does not prevent Discord delivery or throw in caller`() {
        jdbc.sql("ALTER TABLE admin_alert ADD CONSTRAINT test_reject_alert CHECK (kind <> 'HTTP_5XX')").update()
        val messages = LinkedBlockingQueue<Map<String, Any>>()
        val alerts = DiscordErrorAlerts({ messages.add(it) }, history = history)
        try {
            alerts.notify(ErrorAlertKind.HTTP_5XX)
            assertThat(messages.poll(5, TimeUnit.SECONDS)).isNotNull()
            assertThat(count()).isZero()
        } finally {
            alerts.close()
            jdbc.sql("ALTER TABLE admin_alert DROP CONSTRAINT test_reject_alert").update()
        }
    }

    @Test
    fun `disabled mail records startup alert and does not send or add per-call alerts`() {
        val before = countMailAlerts()
        assertThat(before).isEqualTo(1)
        repeat(2) {
            assertThat(emailService.send("person@example.test", "subject", "body")).isEqualTo(EmailResult.DISABLED)
        }
        assertThat(countMailAlerts()).isEqualTo(before)
    }

    private fun countMailAlerts(): Long =
        jdbc.sql("SELECT count(*) FROM admin_alert WHERE kind = 'MAIL_SYSTEM_DISABLED'").query(Long::class.java).single()

    private fun count(): Long =
        jdbc
            .sql(
                "SELECT count(*) FROM admin_alert WHERE kind IN ('HTTP_5XX', 'HOLIDAY_SYNC', 'DDAY_NAME_BACKFILL')",
            ).query(Long::class.java)
            .single()

    private fun status(kind: ErrorAlertKind): String? =
        jdbc
            .sql("SELECT delivery_status FROM admin_alert WHERE kind = :kind")
            .param("kind", kind.name)
            .query(String::class.java)
            .optional()
            .orElse(null)

    private fun awaitStatus(
        kind: ErrorAlertKind,
        expected: String,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline && status(kind) != expected) {
            Thread.sleep(20)
        }
        assertThat(status(kind)).isEqualTo(expected)
    }
}
