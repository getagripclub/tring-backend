package club.getagrip.tring.alert

import jakarta.annotation.PreDestroy
import jakarta.servlet.DispatcherType
import jakarta.servlet.Filter
import jakarta.servlet.RequestDispatcher
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.env.Environment
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.util.EnumMap
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

enum class ErrorAlertKind(
    val description: String,
) {
    DEVICE_REGISTRATION_THRESHOLD("한 계정에 등록된 디바이스가 10대 이상입니다. 신규 디바이스 등록이 발생했습니다."),
    HTTP_5XX("서버 API에서 5xx 응답이 발생했어요."),
    HOLIDAY_SYNC("정기 공휴일 동기화가 실패했어요."),
    MAIL_SYSTEM_DISABLED("이메일 발송 시스템이 활성화되지 않았어요."),
    DDAY_NAME_BACKFILL("일정 제목 암호화 이관에 실패했어요."),
}

@Configuration(proxyBeanMethods = false)
class DiscordErrorAlertsConfiguration {
    @Bean
    fun discordErrorAlerts(
        environment: Environment,
        history: AdminAlertHistory,
    ): DiscordErrorAlerts {
        val configured = environment.getProperty("TRING_DISCORD_ERROR_WEBHOOK_URL").orEmpty().trim()
        val endpoint = configured.takeIf { webhookPattern.matches(it) }
        if (configured.isNotEmpty() && endpoint == null) {
            log.warn("Tring Discord alert webhook URL is invalid; Discord delivery is disabled")
        }
        val client =
            RestClient
                .builder()
                .requestFactory(
                    SimpleClientHttpRequestFactory().apply {
                        setConnectTimeout(Duration.ofSeconds(3))
                        setReadTimeout(Duration.ofSeconds(5))
                    },
                ).build()
        return DiscordErrorAlerts(
            endpoint?.let { url ->
                { payload ->
                    client
                        .post()
                        .uri(url)
                        .header("Content-Type", "application/json")
                        .body(payload)
                        .retrieve()
                        .toBodilessEntity()
                }
            },
            history = history,
        )
    }

    @Bean
    fun errorAlertFilter(alerts: DiscordErrorAlerts): FilterRegistrationBean<Filter> =
        FilterRegistrationBean(
            Filter { request, response, chain ->
                try {
                    chain.doFilter(request, response)
                } finally {
                    val status =
                        (request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) as? Int)
                            ?: (response as? HttpServletResponse)?.status
                    if (status != null && status in 500..599) {
                        alerts.notify(ErrorAlertKind.HTTP_5XX)
                    }
                }
            },
        ).apply {
            order = Ordered.HIGHEST_PRECEDENCE
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR)
        }

    private companion object {
        val log = LoggerFactory.getLogger(DiscordErrorAlertsConfiguration::class.java)
        val webhookPattern = Regex("""https://discord\.com/api/webhooks/[0-9]{17,22}/[A-Za-z0-9_-]+(?:\?thread_id=[0-9]{17,22})?""")
    }
}

class DiscordErrorAlerts internal constructor(
    private val send: ((Map<String, Any>) -> Unit)?,
    private val nanoTime: () -> Long = System::nanoTime,
    private val history: AdminAlertHistory? = null,
) {
    private val lastQueued = EnumMap<ErrorAlertKind, Long>(ErrorAlertKind::class.java)
    private val executor =
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(2), { runnable ->
            Thread(runnable, "tring-discord-alert").apply { isDaemon = true }
        }, ThreadPoolExecutor.AbortPolicy())

    @Synchronized
    fun notify(kind: ErrorAlertKind) {
        if (send == null && history == null) return
        val now = nanoTime()
        if (lastQueued[kind]?.let { now - it < cooldown } == true) return
        val occurredAt = Instant.now()
        try {
            executor.execute { dispatch(kind, occurredAt) }
            lastQueued[kind] = now
        } catch (_: RejectedExecutionException) {
            // Keep request handling nonblocking when the bounded worker is full or stopping.
        }
    }

    private fun dispatch(
        kind: ErrorAlertKind,
        occurredAt: Instant,
    ) {
        val id: UUID? =
            try {
                history?.record(kind, occurredAt)
            } catch (_: RuntimeException) {
                log.warn("Tring alert history insert failed: {}", kind)
                null
            }
        val status =
            if (send == null) {
                AlertDeliveryStatus.DISABLED
            } else {
                try {
                    send(
                        mapOf(
                            "content" to "[Tring] ${kind.description} 자세한 로컬 로그는 운영 서버에서 확인하세요.",
                            "allowed_mentions" to mapOf("parse" to emptyList<String>()),
                        ),
                    )
                    AlertDeliveryStatus.SENT
                } catch (_: RuntimeException) {
                    // An HTTP exception may include the webhook credential; never log it.
                    log.warn("Tring Discord alert delivery failed: {}", kind)
                    AlertDeliveryStatus.FAILED
                }
            }
        if (id != null) {
            try {
                history?.finish(id, status)
            } catch (_: RuntimeException) {
                log.warn("Tring alert history status update failed: {}", kind)
            }
        }
    }

    @PreDestroy
    fun close() {
        executor.shutdownNow()
    }

    private companion object {
        val log = LoggerFactory.getLogger(DiscordErrorAlerts::class.java)
        val cooldown = Duration.ofMinutes(5).toNanos()
    }
}
