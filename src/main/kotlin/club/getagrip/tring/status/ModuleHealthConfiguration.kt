package club.getagrip.tring.status

import club.getagrip.tring.auth.AccessTokens
import club.getagrip.tring.auth.AuthProperties
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.crypto.DdayTagNameIndex
import club.getagrip.tring.notification.PushTransport
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.util.UUID
import javax.sql.DataSource

@Configuration(proxyBeanMethods = false)
internal class ModuleHealthConfiguration {
    // Existing public and deployment probes used the database indicator. Keep one bounded DB validation query.
    @Bean("dbHealthIndicator")
    fun databaseHealth(
        dataSource: DataSource,
        registry: ModuleStatusRegistry,
    ): HealthIndicator {
        registry.configure(ModuleId.DATABASE, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        return HealthIndicator {
            val reachable =
                try {
                    dataSource.connection.use { connection ->
                        connection.createStatement().use { statement ->
                            statement.queryTimeout = 3
                            statement.executeQuery("SELECT 1").use { it.next() && it.getInt(1) == 1 }
                        }
                    }
                } catch (_: Exception) {
                    false
                }
            if (reachable) {
                registry.observe(ModuleId.DATABASE, RuntimeState.UP, RuntimeReason.SUCCEEDED)
                Health.up().build()
            } else {
                registry.observe(ModuleId.DATABASE, RuntimeState.DOWN, RuntimeReason.DATABASE_UNAVAILABLE)
                Health.down().build()
            }
        }
    }

    @Bean("optionalModulesHealthIndicator")
    fun optionalModules(registry: ModuleStatusRegistry): HealthIndicator =
        HealthIndicator {
            val optional = registry.snapshot().modules.filterNot { it.required }
            // DEGRADED is deliberately not a root health DOWN/OUT_OF_SERVICE status.
            val unverified =
                optional.any {
                    it.configuration == ConfigurationState.UNCHECKED ||
                        (it.configuration == ConfigurationState.VALID && it.runtime == RuntimeState.UNKNOWN)
                }
            when {
                optional.any { it.unhealthy() } -> Health.status("DEGRADED").build()
                unverified -> Health.unknown().build()
                else -> Health.up().build()
            }
        }

    // These beans have already passed the actual immutable startup validators if the context reaches this point.
    @Bean
    fun coreModuleStatus(
        registry: ModuleStatusRegistry,
        properties: AuthProperties,
        environment: Environment,
        transport: ObjectProvider<PushTransport>,
        tokens: AccessTokens,
        crypto: DdayNameCrypto,
        tagIndex: DdayTagNameIndex,
    ): CoreModuleStatus = CoreModuleStatus(registry, properties, environment, transport, tokens, crypto, tagIndex)
}

@Component
internal class StartupDatabaseProbe(
    @Qualifier("dbHealthIndicator") private val indicator: HealthIndicator,
) {
    @EventListener(ApplicationReadyEvent::class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    fun checkBeforeReporting() {
        // Reuse the bounded local query before the lowest-priority startup summary.
        indicator.health()
    }
}

internal class CoreModuleStatus(
    private val registry: ModuleStatusRegistry,
    private val properties: AuthProperties,
    private val environment: Environment,
    private val transport: ObjectProvider<PushTransport>,
    private val tokens: AccessTokens,
    private val crypto: DdayNameCrypto,
    private val tagIndex: DdayTagNameIndex,
) {
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent::class)
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
    fun initialized() {
        // Local-only synthetic round trips; no persisted data, account sessions or provider calls.
        val owner = UUID.randomUUID()
        val id = UUID.randomUUID()
        val text = "module-self-check"
        val jwtMatches =
            runCatching {
                tokens.verify(tokens.issue(owner, id))?.let { it.userId == owner && it.sessionId == id } == true
            }.getOrDefault(false)
        check(jwtMatches) { "JWT local self-check failed" }
        check(runCatching { crypto.decrypt(owner, id, crypto.encrypt(owner, id, text)) == text }.getOrDefault(false)) {
            "Data encryption local self-check failed"
        }
        check(runCatching { tagIndex.hash(owner, text).contentEquals(tagIndex.hash(owner, text)) }.getOrDefault(false)) {
            "Tag index local self-check failed"
        }
        if (properties.jwtSecret.isBlank()) {
            registry.configure(ModuleId.JWT, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
        } else {
            validated(ModuleId.JWT)
        }
        validated(ModuleId.DATA_ENCRYPTION)
        validated(ModuleId.TAG_INDEX)
        val enabled = environment.getProperty("tring.push.enabled", "false")
        when {
            enabled.equals("false", ignoreCase = true) -> {
                registry.configure(ModuleId.FCM, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)
            }

            !enabled.equals("true", ignoreCase = true) || transport.ifAvailable == null -> {
                registry.configure(ModuleId.FCM, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
            }
        }
    }

    private fun validated(module: ModuleId) {
        registry.configure(module, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        registry.observe(module, RuntimeState.UP, RuntimeReason.SUCCEEDED)
    }
}
