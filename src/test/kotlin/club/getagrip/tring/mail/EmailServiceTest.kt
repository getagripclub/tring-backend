package club.getagrip.tring.mail

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.mail.MailSendException
import org.springframework.mail.MailSender
import org.springframework.mail.SimpleMailMessage

class EmailServiceTest {
    @Test
    fun `disabled by default and never sends`() {
        context(emptyMap()).use {
            assertThat(it.getBean(EmailService::class.java).send("person@example.test", "test", "body"))
                .isEqualTo(EmailResult.DISABLED)
        }
    }

    @Test
    fun `incomplete or malformed settings disable only email without failing context`() {
        for (missing in listOf("host", "username", "password", "from")) {
            context(validConfig() - "tring.mail.$missing").use {
                assertThat(it.getBean(EmailService::class.java).send("person@example.test", "subject", "body"))
                    .isEqualTo(EmailResult.DISABLED)
            }
        }
        for ((key, value) in listOf("tls" to "NONE", "port" to "0", "port" to "bad-port", "enabled" to "wrong", "from" to "invalid")) {
            context(validConfig() + ("tring.mail.$key" to value)).use {
                assertThat(it.getBean(EmailService::class.java).send("person@example.test", "subject", "body"))
                    .isEqualTo(EmailResult.DISABLED)
            }
        }
    }

    @Test
    fun `SMTP host accepts bare DNS and IP literals without resolving addresses`() {
        val valid = listOf("smtp.example.test", "smtp", "SMTP-1.example.test.", "192.0.2.1", "::1", "2001:db8::1", "::ffff:192.0.2.1")
        for (host in valid) {
            assertThat(isSmtpHost(host)).describedAs(host).isTrue()
            context(validConfig() + ("tring.mail.host" to host)).use {
                assertThat(it.getBean(EmailService::class.java)).isInstanceOf(SmtpEmailService::class.java)
            }
        }
        val invalid =
            listOf(
                "",
                "https://smtp.example.test/path",
                "smtp.example.test:587",
                "smtp.example.test/path",
                "user@smtp.example.test",
                "smtp example.test",
                "smtp_1.example.test",
                "-smtp.example.test",
                "smtp-.example.test",
                "smtp..example.test",
                "192.0.2.999",
                "192.0.2",
                "192.000.2.1",
                "[2001:db8::1]:587",
                "[::1]",
                "::gg",
                "fe80::1%eth0",
                "a".repeat(64) + ".example.test",
            )
        for (host in invalid) {
            assertThat(isSmtpHost(host)).describedAs(host).isFalse()
            context(validConfig() + ("tring.mail.host" to host)).use {
                assertThat(it.getBean(EmailService::class.java).send("person@example.test", "subject", "body"))
                    .isEqualTo(EmailResult.DISABLED)
            }
        }
    }

    @Test
    fun `enabled context initializes without connecting to SMTP`() {
        context(validConfig()).use {
            assertThat(it.getBean(EmailService::class.java)).isInstanceOf(SmtpEmailService::class.java)
        }
    }

    @Test
    fun `both SMTP security modes require TLS and server identity checks`() {
        val config = EmailConfig()
        for (mode in listOf("STARTTLS", "SMTPS")) {
            val properties =
                EmailProperties().apply {
                    enabled = "true"
                    host = "smtp.example.test"
                    username = "user"
                    password = "fixture-secret"
                    from = "sender@example.test"
                    tls = mode
                }
            val sender = config.smtpSender(properties)
            assertThat(sender.javaMailProperties).containsAllEntriesOf(
                mapOf(
                    "mail.smtp.auth" to "true",
                    "mail.smtp.starttls.enable" to (mode == "STARTTLS").toString(),
                    "mail.smtp.starttls.required" to (mode == "STARTTLS").toString(),
                    "mail.smtp.ssl.enable" to (mode == "SMTPS").toString(),
                    "mail.smtp.ssl.checkserveridentity" to "true",
                    "mail.smtp.ssl.protocols" to "TLSv1.2 TLSv1.3",
                    "mail.smtp.connectiontimeout" to "5000",
                    "mail.smtp.timeout" to "10000",
                    "mail.smtp.writetimeout" to "10000",
                    "mail.debug" to "false",
                    "mail.debug.auth" to "false",
                ),
            )
            assertThat(sender.defaultEncoding).isEqualTo("UTF-8")
        }
    }

    @Test
    fun `single recipient and plain message passed to transport`() {
        val transport = mock(MailSender::class.java)
        val service = SmtpEmailService(transport, "sender@example.test")
        val expected = message()
        assertThat(service.send("person@example.test", "제목", "본문")).isEqualTo(EmailResult.ACCEPTED)
        verify(transport).send(expected)
    }

    @Test
    fun `invalid headers and recipient lists never reach transport`() {
        val transport = mock(MailSender::class.java)
        val service = SmtpEmailService(transport, "sender@example.test")
        listOf("invalid", "a@example.test,b@example.test", "A <a@example.test>", "a@example.test\r\nBcc:b@example.test")
            .forEach { assertThat(service.send(it, "subject", "body")).isEqualTo(EmailResult.INVALID_MESSAGE) }
        assertThat(service.send("person@example.test", "subject\r\nBcc:x@example.test", "body"))
            .isEqualTo(EmailResult.INVALID_MESSAGE)
        verifyNoInteractions(transport)
    }

    @Test
    fun `transport failure exposes only a sanitized enum`() {
        val transport = mock(MailSender::class.java)
        doThrow(MailSendException("fixture-secret person@example.test 본문")).`when`(transport).send(message())
        val result = SmtpEmailService(transport, "sender@example.test").send("person@example.test", "제목", "본문")
        assertThat(result).isEqualTo(EmailResult.FAILED)
        assertThat(result.toString()).isEqualTo("FAILED")
    }

    private fun message() =
        SimpleMailMessage().apply {
            from = "sender@example.test"
            setTo("person@example.test")
            subject = "제목"
            text = "본문"
        }

    private fun validConfig(): Map<String, Any> =
        mapOf(
            "tring.mail.enabled" to "true",
            "tring.mail.host" to "smtp.example.test",
            "tring.mail.username" to "user",
            "tring.mail.password" to "fixture-secret",
            "tring.mail.from" to "sender@example.test",
        )

    private fun context(values: Map<String, Any>): AnnotationConfigApplicationContext =
        AnnotationConfigApplicationContext().apply {
            environment.propertySources.addFirst(MapPropertySource("fixture", values))
            register(EmailConfig::class.java)
            try {
                refresh()
            } catch (failure: Exception) {
                close()
                throw failure
            }
        }
}
