package club.getagrip.tring.mail

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.net.InetAddress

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
                if (!isSmtpHost(host)) add("TRING_MAIL_HOST")
                if (port.toIntOrNull()?.let { it in 1..65535 } != true) add("TRING_MAIL_PORT")
                if (username.isBlank()) add("TRING_MAIL_USERNAME")
                if (password.isBlank()) add("TRING_MAIL_PASSWORD")
                if (!isMailbox(from)) add("TRING_MAIL_FROM")
                if (tls !in setOf("STARTTLS", "SMTPS")) add("TRING_MAIL_TLS")
            }
        }
}

private val dnsLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
private val numericHost = Regex("[0-9.]+")
private val ipv6Literal = Regex("[0-9A-Fa-f:.]+")

internal fun isSmtpHost(host: String): Boolean {
    // Accept only bare IP literals or DNS names, never DNS-resolve during startup.
    if (':' in host) {
        return ipv6Literal.matches(host) &&
            try {
                InetAddress.ofLiteral(host)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
    }
    if (numericHost.matches(host)) {
        val octets = host.split('.')
        return octets.size == 4 &&
            octets.all { part ->
                part.length in 1..3 && (part.length == 1 || !part.startsWith("0")) &&
                    part.toIntOrNull()?.let { it in 0..255 } == true
            }
    }
    val name = host.removeSuffix(".")
    return name.length in 1..253 && name.split('.').all(dnsLabel::matches)
}

@Configuration
@EnableConfigurationProperties(EmailProperties::class)
class EmailConfig {
    @Bean
    fun emailService(
        properties: EmailProperties,
        moduleStatus: ModuleStatusRegistry? = null,
    ): EmailService {
        val problems = properties.configurationProblems()
        when {
            properties.enabled.equals(
                "false",
                ignoreCase = true,
            ) -> moduleStatus?.configure(ModuleId.EMAIL, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)

            !properties.enabled.equals(
                "true",
                ignoreCase = true,
            ) -> moduleStatus?.configure(ModuleId.EMAIL, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)

            problems.isEmpty() -> moduleStatus?.configure(ModuleId.EMAIL, ConfigurationState.VALID, ConfigurationReason.VALIDATED)

            listOf(properties.host, properties.username, properties.password, properties.from).any {
                it.isBlank()
            } -> moduleStatus?.configure(ModuleId.EMAIL, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)

            else -> moduleStatus?.configure(ModuleId.EMAIL, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
        }
        return if (problems.isEmpty()) {
            SmtpEmailService(smtpSender(properties), properties.from, moduleStatus)
        } else {
            EmailService { _, _, _ -> EmailResult.DISABLED }
        }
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
