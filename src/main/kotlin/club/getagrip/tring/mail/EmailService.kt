package club.getagrip.tring.mail

import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import org.springframework.mail.MailException
import org.springframework.mail.MailSender
import org.springframework.mail.SimpleMailMessage

fun interface EmailService {
    fun send(
        recipient: String,
        subject: String,
        body: String,
    ): EmailResult
}

enum class EmailResult {
    ACCEPTED,
    DISABLED,
    INVALID_MESSAGE,
    FAILED,
}

internal class SmtpEmailService(
    private val sender: MailSender,
    private val senderAddress: String,
) : EmailService {
    override fun send(
        recipient: String,
        subject: String,
        body: String,
    ): EmailResult {
        if (!isMailbox(recipient) || subject.isBlank() || subject.any { it.isISOControl() }) {
            return EmailResult.INVALID_MESSAGE
        }
        return try {
            sender.send(
                SimpleMailMessage().apply {
                    setFrom(senderAddress)
                    setTo(recipient)
                    setSubject(subject)
                    setText(body)
                },
            )
            EmailResult.ACCEPTED
        } catch (_: MailException) {
            // MailException can contain credentials, addresses, message content, and upstream SMTP text.
            EmailResult.FAILED
        }
    }
}

internal fun isMailbox(value: String): Boolean {
    if (value.isBlank() || value.any { it.isWhitespace() || it.isISOControl() }) return false
    return try {
        val address = InternetAddress(value, true)
        address.validate()
        !address.isGroup && address.personal == null && address.address == value
    } catch (_: AddressException) {
        false
    }
}
