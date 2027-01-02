package club.getagrip.tring.mail

import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicBoolean

@Component
class EmailStartupAlert(
    private val properties: EmailProperties,
) {
    private val reported = AtomicBoolean(false)

    @EventListener(ApplicationReadyEvent::class)
    fun reportOnce() {
        if (!reported.compareAndSet(false, true)) return
        val problems = properties.configurationProblems()
        if (problems.isEmpty()) return
        log.warn("Tring mail system is not enabled; check configuration keys: {}", problems.joinToString(", "))
    }

    private companion object {
        val log = LoggerFactory.getLogger(EmailStartupAlert::class.java)
    }
}
