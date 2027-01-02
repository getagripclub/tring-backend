package club.getagrip.tring.alert

import club.getagrip.tring.status.ConfigurationReason
import club.getagrip.tring.status.ConfigurationState
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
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
    MODULE_STARTUP_SUMMARY("Startup module summary"),
    MODULE_GOOGLE_LOGIN_UNAVAILABLE("GOOGLE_LOGIN 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_GOOGLE_LOGIN_RECOVERED("GOOGLE_LOGIN 모듈이 복구되었습니다."),
    MODULE_APPLE_LOGIN_UNAVAILABLE("APPLE_LOGIN 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_APPLE_LOGIN_RECOVERED("APPLE_LOGIN 모듈이 복구되었습니다."),
    MODULE_KAKAO_LOGIN_UNAVAILABLE("KAKAO_LOGIN 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_KAKAO_LOGIN_RECOVERED("KAKAO_LOGIN 모듈이 복구되었습니다."),
    MODULE_NAVER_LOGIN_UNAVAILABLE("NAVER_LOGIN 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_NAVER_LOGIN_RECOVERED("NAVER_LOGIN 모듈이 복구되었습니다."),
    MODULE_GOOGLE_REVOCATION_UNAVAILABLE("GOOGLE_REVOCATION 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_GOOGLE_REVOCATION_RECOVERED("GOOGLE_REVOCATION 모듈이 복구되었습니다."),
    MODULE_APPLE_REVOCATION_UNAVAILABLE("APPLE_REVOCATION 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_APPLE_REVOCATION_RECOVERED("APPLE_REVOCATION 모듈이 복구되었습니다."),
    MODULE_KAKAO_REVOCATION_UNAVAILABLE("KAKAO_REVOCATION 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_KAKAO_REVOCATION_RECOVERED("KAKAO_REVOCATION 모듈이 복구되었습니다."),
    MODULE_NAVER_REVOCATION_UNAVAILABLE("NAVER_REVOCATION 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_NAVER_REVOCATION_RECOVERED("NAVER_REVOCATION 모듈이 복구되었습니다."),
    MODULE_EMAIL_UNAVAILABLE("EMAIL 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_EMAIL_RECOVERED("EMAIL 모듈이 복구되었습니다."),
    PUSH_DELIVERY_FAILED("일정 푸시 발송이 최종 실패했습니다. 배치 결과 로그를 확인해 주세요."),
    MODULE_FCM_UNAVAILABLE("FCM 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_FCM_RECOVERED("FCM 모듈이 복구되었습니다."),
    MODULE_HOLIDAY_SYNC_UNAVAILABLE("HOLIDAY_SYNC 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_HOLIDAY_SYNC_RECOVERED("HOLIDAY_SYNC 모듈이 복구되었습니다."),
    MODULE_DISCORD_UNAVAILABLE("DISCORD 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_DISCORD_RECOVERED("DISCORD 모듈이 복구되었습니다."),
    MODULE_JWT_UNAVAILABLE("JWT 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_JWT_RECOVERED("JWT 모듈이 복구되었습니다."),
    MODULE_DATABASE_UNAVAILABLE("DATABASE 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_DATABASE_RECOVERED("DATABASE 모듈이 복구되었습니다."),
    MODULE_DATA_ENCRYPTION_UNAVAILABLE("DATA_ENCRYPTION 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_DATA_ENCRYPTION_RECOVERED("DATA_ENCRYPTION 모듈이 복구되었습니다."),
    MODULE_TAG_INDEX_UNAVAILABLE("TAG_INDEX 모듈에 설정 또는 동작 문제가 발생했습니다."),
    MODULE_TAG_INDEX_RECOVERED("TAG_INDEX 모듈이 복구되었습니다."),
}

@Configuration(proxyBeanMethods = false)
class DiscordErrorAlertsConfiguration {
    @Bean
    fun discordErrorAlerts(
        environment: Environment,
        history: AdminAlertHistory,
        moduleStatus: ModuleStatusRegistry? = null,
    ): DiscordErrorAlerts {
        val configured = environment.getProperty("TRING_DISCORD_ERROR_WEBHOOK_URL").orEmpty().trim()
        val endpoint = configured.takeIf { webhookPattern.matches(it) }
        when {
            configured.isEmpty() -> {
                moduleStatus?.configure(
                    ModuleId.DISCORD,
                    ConfigurationState.MISSING,
                    ConfigurationReason.MISSING_SETTING,
                )
            }

            endpoint == null -> {
                moduleStatus?.configure(ModuleId.DISCORD, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
            }

            else -> {
                moduleStatus?.configure(ModuleId.DISCORD, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
            }
        }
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
            moduleStatus = moduleStatus,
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
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    private val lastQueued = EnumMap<ErrorAlertKind, Long>(ErrorAlertKind::class.java)
    private val executor =
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(64), { runnable ->
            Thread(runnable, "tring-discord-alert").apply { isDaemon = true }
        }, ThreadPoolExecutor.AbortPolicy())

    @Synchronized
    fun notify(kind: ErrorAlertKind) = enqueue(kind, sendDiscord = true, applyCooldown = true)

    // Module transitions are already deduplicated by the per-instance registry; a real recovery and
    // subsequent outage must not disappear because a previous event happened within the cooldown.
    @Synchronized
    internal fun notifyModule(
        kind: ErrorAlertKind,
        sendDiscord: Boolean,
    ) = enqueue(kind, sendDiscord, applyCooldown = false)

    @Synchronized
    internal fun notifyStartup(
        kinds: List<ErrorAlertKind>,
        content: String,
    ) {
        if (send == null && history == null) return
        val occurredAt = Instant.now()
        try {
            executor.execute { dispatch(kinds, occurredAt, true, content) }
        } catch (_: RejectedExecutionException) {
            log.warn("Tring startup summary queue full or stopping")
        }
    }

    private fun enqueue(
        kind: ErrorAlertKind,
        sendDiscord: Boolean,
        applyCooldown: Boolean,
    ) {
        if ((send == null || !sendDiscord) && history == null) return
        val now = nanoTime()
        if (applyCooldown && lastQueued[kind]?.let { now - it < cooldown } == true) return
        val occurredAt = Instant.now()
        try {
            executor.execute { dispatch(listOf(kind), occurredAt, sendDiscord, "[Tring] ${kind.description} 자세한 로컬 로그는 운영 서버에서 확인하세요.") }
            if (applyCooldown) lastQueued[kind] = now
        } catch (_: RejectedExecutionException) {
            // Keep request handling nonblocking when the bounded worker is full or stopping.
            log.warn("Tring alert queue full or stopping: {}", kind)
        }
    }

    private fun dispatch(
        kinds: List<ErrorAlertKind>,
        occurredAt: Instant,
        sendDiscord: Boolean,
        content: String,
    ) {
        val ids =
            kinds.mapNotNull { kind ->
                try {
                    history?.record(kind, occurredAt)
                } catch (_: RuntimeException) {
                    log.warn("Tring alert history insert failed: {}", kind)
                    null
                }
            }
        val status =
            if (send == null || !sendDiscord) {
                AlertDeliveryStatus.DISABLED
            } else {
                try {
                    send(
                        mapOf(
                            "content" to content,
                            "allowed_mentions" to mapOf("parse" to emptyList<String>()),
                        ),
                    )
                    moduleStatus?.observe(ModuleId.DISCORD, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                    AlertDeliveryStatus.SENT
                } catch (_: RuntimeException) {
                    // An HTTP exception may include the webhook credential; never log it.
                    log.warn("Tring Discord alert delivery failed: {}", kinds.first())
                    moduleStatus?.observe(ModuleId.DISCORD, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
                    AlertDeliveryStatus.FAILED
                }
            }
        ids.forEach { id ->
            try {
                history?.finish(id, status)
            } catch (_: RuntimeException) {
                log.warn("Tring alert history status update failed: {}", kinds.first())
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
