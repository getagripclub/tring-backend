package club.getagrip.tring.mail

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSenderImpl

@ConfigurationProperties("tring.mail")
class EmailProperties {
    var enabled: String = "false"
    var host: String = ""
    var port: String = "587"
    var username: String = ""
    var password: String = ""
    var from: String = ""
    var tls: String = "STARTTLS"

    internal fun configurationProblems(): List<String> =
        if (!enabled.equals("true", ignoreCase = true)) {
            listOf("TRING_MAIL_ENABLED")
        } else {
            buildList {
                if (host.isBlank() || host.any { it.isWhitespace() || it.isISOControl() }) add("TRING_MAIL_HOST")
                if (port.toIntOrNull()?.let { it in 1..65535 } != true) add("TRING_MAIL_PORT")
                if (username.isBlank()) add("TRING_MAIL_USERNAME")
                if (password.isBlank()) add("TRING_MAIL_PASSWORD")
                if (!isMailbox(from)) add("TRING_MAIL_FROM")
                if (tls !in setOf("STARTTLS", "SMTPS")) add("TRING_MAIL_TLS")
            }
        }
}

@Configuration
@EnableConfigurationProperties(EmailProperties::class)
class EmailConfig {
    @Bean
    fun emailService(properties: EmailProperties): EmailService =
        if (properties.configurationProblems().isEmpty()) {
            SmtpEmailService(smtpSender(properties), properties.from)
        } else {
            EmailService { _, _, _ -> EmailResult.DISABLED }
        }

    internal fun smtpSender(properties: EmailProperties): JavaMailSenderImpl {
        check(properties.configurationProblems().isEmpty()) { "Mail system is not enabled" }

        val startTls = properties.tls == "STARTTLS"
        return JavaMailSenderImpl().apply {
            host = properties.host
            port = properties.port.toInt()
            username = properties.username
            password = properties.password
            defaultEncoding = Charsets.UTF_8.name()
            javaMailProperties.apply {
                setProperty("mail.smtp.auth", "true")
                setProperty("mail.smtp.starttls.enable", startTls.toString())
                setProperty("mail.smtp.starttls.required", startTls.toString())
                setProperty("mail.smtp.ssl.enable", (!startTls).toString())
                setProperty("mail.smtp.ssl.checkserveridentity", "true")
                setProperty("mail.smtp.ssl.protocols", "TLSv1.2 TLSv1.3")
                setProperty("mail.smtp.connectiontimeout", "5000")
                setProperty("mail.smtp.timeout", "10000")
                setProperty("mail.smtp.writetimeout", "10000")
                setProperty("mail.debug", "false")
                setProperty("mail.debug.auth", "false")
            }
        }
    }
}
