package club.getagrip.tring.mail

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension

@ExtendWith(OutputCaptureExtension::class)
class EmailStartupAlertTest {
    @Test
    fun `default disabled alerts only once with configuration key`(output: CapturedOutput) {
        val alerts = mock(DiscordErrorAlerts::class.java)
        val listener = EmailStartupAlert(EmailProperties(), alerts)
        listener.reportOnce()
        listener.reportOnce()
        verify(alerts).notify(ErrorAlertKind.MAIL_SYSTEM_DISABLED)
        assertThat(output.all).containsOnlyOnce("Tring mail system is not enabled")
        assertThat(output.all).contains("TRING_MAIL_ENABLED")
    }

    @Test
    fun `invalid settings log only key names and no values`(output: CapturedOutput) {
        val alerts = mock(DiscordErrorAlerts::class.java)
        val properties =
            EmailProperties().apply {
                enabled = "true"
                host = "https://fixture-private-host/path"
                port = "fixture-secret-port"
                username = "fixture-secret-user"
                password = "fixture-secret-password"
                from = "fixture-secret-from"
                tls = "fixture-secret-tls"
            }
        val listener = EmailStartupAlert(properties, alerts)
        listener.reportOnce()
        listener.reportOnce()
        verify(alerts).notify(ErrorAlertKind.MAIL_SYSTEM_DISABLED)
        assertThat(output.all).containsOnlyOnce("Tring mail system is not enabled")
        assertThat(output.all).contains("TRING_MAIL_HOST", "TRING_MAIL_PORT", "TRING_MAIL_FROM", "TRING_MAIL_TLS")
        assertThat(output.all).doesNotContain("fixture-private-host", "fixture-secret")
    }

    @Test
    fun `valid enabled configuration does not alert or log`(output: CapturedOutput) {
        val alerts = mock(DiscordErrorAlerts::class.java)
        val properties =
            EmailProperties().apply {
                enabled = "true"
                host = "smtp.example.test"
                username = "user"
                password = "fixture-secret"
                from = "sender@example.test"
            }
        EmailStartupAlert(properties, alerts).reportOnce()
        verifyNoInteractions(alerts)
        assertThat(output.all).doesNotContain("mail system is not enabled", "fixture-secret")
    }
}
