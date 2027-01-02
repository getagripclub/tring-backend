package club.getagrip.tring.status

import club.getagrip.tring.mail.EmailResult
import club.getagrip.tring.mail.SmtpEmailService
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.boot.SpringApplication
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.health.contributor.Status
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.mail.MailSendException
import org.springframework.mail.MailSender
import org.springframework.mail.SimpleMailMessage
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.time.Clock
import java.time.Duration
import java.util.function.Supplier
import javax.sql.DataSource

class ModuleHealthIndicatorTest {
    private val registry = ModuleStatusRegistry(StorageClock(Clock.systemUTC()), ApplicationEventPublisher {})

    @Test
    fun `db probe fails closed then recovers without leaking the exception`() {
        val dataSource = mock(DataSource::class.java)
        val connection = mock(Connection::class.java)
        val statement = mock(Statement::class.java)
        val rows = mock(ResultSet::class.java)
        `when`(dataSource.connection).thenThrow(SQLException("secret-db-url")).thenReturn(connection)
        `when`(connection.createStatement()).thenReturn(statement)
        `when`(statement.executeQuery("SELECT 1")).thenReturn(rows)
        `when`(rows.next()).thenReturn(true)
        `when`(rows.getInt(1)).thenReturn(1)
        val indicator = ModuleHealthConfiguration().databaseHealth(dataSource, registry)
        val failure = requireNotNull(indicator.health())
        assertThat(failure.status).isEqualTo(Status.DOWN)
        assertThat(state(ModuleId.DATABASE).runtime).isEqualTo(RuntimeState.DOWN)
        assertThat(failure.details).isEmpty()
        assertThat(requireNotNull(indicator.health()).status).isEqualTo(Status.UP)
        assertThat(state(ModuleId.DATABASE).lastSuccessAt).isNotNull()
    }

    @Test
    fun `ApplicationReady queries database before the startup summary on success and failure`() {
        for (reachable in listOf(true, false)) {
            val events = mutableListOf<Any>()
            val observed = ModuleStatusRegistry(StorageClock(Clock.systemUTC()), ApplicationEventPublisher { events.add(it) })
            val dataSource = mock(DataSource::class.java)
            val connection = mock(Connection::class.java)
            val statement = mock(Statement::class.java)
            val rows = mock(ResultSet::class.java)
            `when`(dataSource.connection).thenReturn(connection)
            `when`(connection.createStatement()).thenReturn(statement)
            if (reachable) {
                `when`(statement.executeQuery("SELECT 1")).thenReturn(rows)
                `when`(rows.next()).thenReturn(true)
                `when`(rows.getInt(1)).thenReturn(1)
            } else {
                `when`(statement.executeQuery("SELECT 1")).thenThrow(SQLException("synthetic secret"))
            }
            val indicator = ModuleHealthConfiguration().databaseHealth(dataSource, observed)
            AnnotationConfigApplicationContext().use { context ->
                context.registerBean(ModuleStatusRegistry::class.java, Supplier { observed })
                context.registerBean(StartupDatabaseProbe::class.java, Supplier { StartupDatabaseProbe(indicator) })
                context.refresh()
                context.publishEvent(
                    ApplicationReadyEvent(SpringApplication(ModuleHealthIndicatorTest::class.java), emptyArray(), context, Duration.ZERO),
                )
                val summary = events.single() as ModuleStartupSummary
                val database = summary.snapshot.modules.single { it.module == ModuleId.DATABASE }
                assertThat(database.runtime).isEqualTo(if (reachable) RuntimeState.UP else RuntimeState.DOWN)
                assertThat(database.runtimeReason).isEqualTo(if (reachable) RuntimeReason.SUCCEEDED else RuntimeReason.DATABASE_UNAVAILABLE)
                assertThat(summary.discordContent()).doesNotContain("synthetic secret")
                verify(statement).queryTimeout = 3
                verify(statement).executeQuery("SELECT 1")
            }
        }
    }

    @Test
    fun `smtp reports real send outcome and ignores invalid input`() {
        registry.configure(ModuleId.EMAIL, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        val mailer = mock(MailSender::class.java)
        val message =
            SimpleMailMessage().apply {
                from = "sender@example.test"
                setTo("test@example.test")
                subject = "subject"
                text = "body"
            }
        doThrow(MailSendException("SENTINEL_PRIVATE_SMTP_ERROR")).doNothing().`when`(mailer).send(message)
        val service = SmtpEmailService(mailer, "sender@example.test", registry)
        assertThat(service.send("not-an-address", "subject", "body")).isEqualTo(EmailResult.INVALID_MESSAGE)
        assertThat(state(ModuleId.EMAIL).runtime).isEqualTo(RuntimeState.UNKNOWN)
        assertThat(service.send("test@example.test", "subject", "body")).isEqualTo(EmailResult.FAILED)
        assertThat(state(ModuleId.EMAIL).runtime).isEqualTo(RuntimeState.DOWN)
        assertThat(service.send("test@example.test", "subject", "body")).isEqualTo(EmailResult.ACCEPTED)
        assertThat(state(ModuleId.EMAIL).runtime).isEqualTo(RuntimeState.UP)
        assertThat(registry.snapshot().toString()).doesNotContain("SENTINEL_PRIVATE_SMTP_ERROR", "test@example.test")
    }

    private fun state(module: ModuleId) = registry.snapshot().modules.single { it.module == module }
}
