package club.getagrip.tring.alert

import club.getagrip.tring.mail.EmailResult
import club.getagrip.tring.mail.EmailService
import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleAlertListener
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStartupSummary
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.ModuleTransition
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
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
        awaitStatus(ErrorAlertKind.MODULE_STARTUP_SUMMARY, "DISABLED")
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

    @Test
    fun `startup summary sends one message with distinct states and retains live transitions`() {
        val messages = LinkedBlockingQueue<Map<String, Any>>()
        lateinit var listener: ModuleAlertListener
        val registry =
            ModuleStatusRegistry(
                StorageClock(Clock.systemUTC()),
                ApplicationEventPublisher { event ->
                    when (event) {
                        is ModuleStartupSummary -> listener.onStartup(event)
                        is ModuleTransition -> listener.onTransition(event)
                    }
                },
            )
        val alerts = DiscordErrorAlerts({ messages.add(it) }, moduleStatus = registry)
        listener = ModuleAlertListener(alerts)
        try {
            registry.configure(ModuleId.EMAIL, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)
            registry.configure(ModuleId.APPLE_LOGIN, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
            registry.configure(ModuleId.KAKAO_LOGIN, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
            registry.configure(ModuleId.GOOGLE_LOGIN, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            registry.configure(ModuleId.JWT, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            registry.observe(ModuleId.JWT, RuntimeState.UP, RuntimeReason.SUCCEEDED)
            registry.configure(ModuleId.FCM, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            registry.observe(ModuleId.FCM, RuntimeState.DOWN, RuntimeReason.AUTHORIZATION_FAILED)
            registry.startReporting()
            registry.startReporting()
            val payload = messages.poll(5, TimeUnit.SECONDS)
            assertThat(payload).isNotNull()
            val content = payload!!["content"].toString()
            assertThat(content.length).isLessThanOrEqualTo(2000)
            assertThat(content).contains(
                "EMAIL: DISABLED/INTENTIONALLY_DISABLED",
                "APPLE_LOGIN: INVALID/INVALID_SETTING",
                "KAKAO_LOGIN: MISSING/MISSING_SETTING",
                "GOOGLE_LOGIN: VALID/VALIDATED; UNKNOWN/NOT_OBSERVED",
                "JWT: VALID/VALIDATED; UP/SUCCEEDED",
                "FCM: VALID/VALIDATED; DOWN/AUTHORIZATION_FAILED",
                "NAVER_LOGIN: UNCHECKED/NOT_CHECKED",
            )
            assertThat(payload["allowed_mentions"]).isEqualTo(mapOf("parse" to emptyList<String>()))
            assertThat(messages.poll(200, TimeUnit.MILLISECONDS)).isNull()
            registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
            assertThat(messages.poll(5, TimeUnit.SECONDS)?.get("content").toString()).contains("GOOGLE_LOGIN")
            registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.UP, RuntimeReason.SUCCEEDED)
            assertThat(messages.poll(5, TimeUnit.SECONDS)?.get("content").toString()).contains("GOOGLE_LOGIN")
            registry.observe(ModuleId.DISCORD, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
            assertThat(messages.poll(200, TimeUnit.MILLISECONDS)).isNull()
        } finally {
            alerts.close()
        }
    }

    @Test
    fun `all history rows share one startup delivery outcome`() {
        val kinds =
            listOf(
                ErrorAlertKind.MODULE_STARTUP_SUMMARY,
                ErrorAlertKind.MODULE_APPLE_LOGIN_UNAVAILABLE,
                ErrorAlertKind.MAIL_SYSTEM_DISABLED,
            )
        val selected = "kind IN ('MODULE_STARTUP_SUMMARY', 'MODULE_APPLE_LOGIN_UNAVAILABLE', 'MAIL_SYSTEM_DISABLED')"

        fun finished(status: String): List<String?> =
            jdbc
                .sql("SELECT kind FROM admin_alert WHERE $selected AND delivery_status = :status AND finished_at IS NOT NULL")
                .param("status", status)
                .query(String::class.java)
                .list()

        val messages = LinkedBlockingQueue<Map<String, Any>>()
        val success = DiscordErrorAlerts({ messages.add(it) }, history = history)
        val failedAttempts = LinkedBlockingQueue<Unit>()
        val failure =
            DiscordErrorAlerts({
                failedAttempts.add(Unit)
                error("synthetic failure")
            }, history = history)
        try {
            success.notifyStartup(kinds, "Synthetic startup summary")
            assertThat(messages.poll(5, TimeUnit.SECONDS)).isNotNull()
            failure.notifyStartup(kinds, "Synthetic startup summary")
            assertThat(failedAttempts.poll(5, TimeUnit.SECONDS)).isNotNull()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while ((finished("SENT").size < kinds.size || finished("FAILED").size < kinds.size) && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            assertThat(finished("SENT")).containsExactlyInAnyOrderElementsOf(kinds.map { it.name })
            assertThat(finished("FAILED")).containsExactlyInAnyOrderElementsOf(kinds.map { it.name })
            assertThat(messages.poll(200, TimeUnit.MILLISECONDS)).isNull()
            assertThat(failedAttempts.poll(200, TimeUnit.MILLISECONDS)).isNull()
        } finally {
            success.close()
            failure.close()
            jdbc.sql("DELETE FROM admin_alert WHERE $selected AND delivery_status IN ('SENT', 'FAILED')").update()
        }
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
