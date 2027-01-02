package club.getagrip.tring.status

import club.getagrip.tring.time.StorageClock
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.EnumMap
import java.util.UUID

enum class ModuleId(
    val required: Boolean = false,
) {
    GOOGLE_LOGIN,
    APPLE_LOGIN,
    KAKAO_LOGIN,
    NAVER_LOGIN,
    GOOGLE_REVOCATION,
    APPLE_REVOCATION,
    KAKAO_REVOCATION,
    NAVER_REVOCATION,
    EMAIL,
    FCM,
    HOLIDAY_SYNC,
    DISCORD,
    JWT(true),
    DATABASE(true),
    DATA_ENCRYPTION(true),
    TAG_INDEX(true),
}

enum class ConfigurationState { UNCHECKED, DISABLED, MISSING, INVALID, VALID }

enum class RuntimeState { UNKNOWN, UP, DOWN }

enum class ConfigurationReason {
    NOT_CHECKED,
    INTENTIONALLY_DISABLED,
    CLIENT_MANAGED,
    UNSUPPORTED,
    MISSING_SETTING,
    INVALID_SETTING,
    VALIDATED,
}

enum class RuntimeReason {
    NOT_OBSERVED,
    SUCCEEDED,
    PROVIDER_UNAVAILABLE,
    AUTHORIZATION_FAILED,
    DATABASE_UNAVAILABLE,
    OPERATION_FAILED,
}

data class ModuleSnapshot(
    val module: ModuleId,
    val required: Boolean = module.required,
    val configuration: ConfigurationState = ConfigurationState.UNCHECKED,
    val configurationReason: ConfigurationReason = ConfigurationReason.NOT_CHECKED,
    val runtime: RuntimeState = RuntimeState.UNKNOWN,
    val runtimeReason: RuntimeReason = RuntimeReason.NOT_OBSERVED,
    val configurationCheckedAt: Instant? = null,
    val lastCheckedAt: Instant? = null,
    val lastSuccessAt: Instant? = null,
    val changedAt: Instant? = null,
) {
    internal fun unhealthy(): Boolean =
        configuration in setOf(ConfigurationState.MISSING, ConfigurationState.INVALID) || runtime == RuntimeState.DOWN
}

data class ModuleStatusView(
    val instanceId: UUID,
    val modules: List<ModuleSnapshot>,
)

internal data class ModuleStartupSummary(
    val snapshot: ModuleStatusView,
) {
    val lines: List<String> =
        snapshot.modules.map {
            "${it.module}: ${it.configuration}/${it.configurationReason}; ${it.runtime}/${it.runtimeReason}"
        }
}

internal data class ModuleTransition(
    val module: ModuleId,
    val recovered: Boolean,
    val configurationFailure: Boolean,
)

/** The current snapshot lives in this process only; a candidate slot cannot overwrite the active slot. */
@Service
class ModuleStatusRegistry(
    private val clock: StorageClock,
    private val publisher: ApplicationEventPublisher,
) {
    private val instanceId = UUID.randomUUID()
    private val states =
        EnumMap<ModuleId, ModuleSnapshot>(ModuleId::class.java).apply {
            ModuleId.entries.forEach { put(it, ModuleSnapshot(it)) }
        }
    private var reporting = false

    @Synchronized
    fun snapshot(): ModuleStatusView = ModuleStatusView(instanceId, ModuleId.entries.map { states.getValue(it) })

    @Synchronized
    fun configure(
        module: ModuleId,
        state: ConfigurationState,
        reason: ConfigurationReason,
    ) {
        val old = states.getValue(module)
        val now = clock.instant()
        val new =
            old.copy(
                configuration = state,
                configurationReason = reason,
                configurationCheckedAt = now,
                runtime = if (state == ConfigurationState.VALID) old.runtime else RuntimeState.UNKNOWN,
                runtimeReason = if (state == ConfigurationState.VALID) old.runtimeReason else RuntimeReason.NOT_OBSERVED,
            )
        replace(old, new, now)
    }

    @Synchronized
    fun observe(
        module: ModuleId,
        state: RuntimeState,
        reason: RuntimeReason,
    ) {
        val old = states.getValue(module)
        // A disabled or invalid module cannot become healthy merely due to a request outcome.
        if (old.configuration !in setOf(ConfigurationState.VALID, ConfigurationState.UNCHECKED)) return
        val now = clock.instant()
        val new =
            old.copy(
                runtime = state,
                runtimeReason = reason,
                lastCheckedAt = now,
                lastSuccessAt = if (state == RuntimeState.UP) now else old.lastSuccessAt,
            )
        replace(old, new, now)
    }

    private fun replace(
        old: ModuleSnapshot,
        new: ModuleSnapshot,
        now: Instant,
    ) {
        val changed =
            old.configuration != new.configuration || old.configurationReason != new.configurationReason ||
                old.runtime != new.runtime || old.runtimeReason != new.runtimeReason
        states[new.module] = if (changed) new.copy(changedAt = now) else new
        if (reporting && changed) {
            if (new.unhealthy() && !old.unhealthy()) emit(new, false)
            if (old.unhealthy() && !new.unhealthy() && new.configuration == ConfigurationState.VALID) emit(new, true)
        }
    }

    @EventListener(ApplicationReadyEvent::class)
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Synchronized
    fun startReporting() {
        if (reporting) return
        reporting = true
        val summary = ModuleStartupSummary(snapshot())
        summary.snapshot.modules.zip(summary.lines).forEach { (module, status) ->
            if (module.unhealthy()) {
                log.warn("Module startup status (instance {}): {}", instanceId, status)
            } else {
                log.info("Module startup status (instance {}): {}", instanceId, status)
            }
        }
        try {
            publisher.publishEvent(summary)
        } catch (_: RuntimeException) {
            log.warn("Module startup summary could not be queued")
        }
    }

    private fun emit(
        snapshot: ModuleSnapshot,
        recovered: Boolean,
    ) {
        val text = if (recovered) "recovered" else "unavailable"
        if (recovered) {
            log.info("Module {} {} (instance {})", snapshot.module, text, instanceId)
        } else {
            log.warn(
                "Module {} {}: {}/{} (instance {})",
                snapshot.module,
                text,
                snapshot.configurationReason,
                snapshot.runtimeReason,
                instanceId,
            )
        }
        try {
            publisher.publishEvent(ModuleTransition(snapshot.module, recovered, snapshot.configuration != ConfigurationState.VALID))
        } catch (_: RuntimeException) {
            // Status reporting must never change a request's result.
            log.warn("Module transition alert could not be queued: {}", snapshot.module)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(ModuleStatusRegistry::class.java)
    }
}
