package club.getagrip.tring.status

import club.getagrip.tring.alert.ErrorAlertKind
import club.getagrip.tring.notification.FcmPushTransport
import club.getagrip.tring.time.StorageClock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.env.MockEnvironment
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class ModuleStatusRegistryTest {
    private val now = MutableClock()
    private val events = mutableListOf<Any>()
    private val registry = ModuleStatusRegistry(StorageClock(now), ApplicationEventPublisher { events.add(it) })

    @Test
    fun `configuration and real observations are distinct with deduplication and recovery`() {
        registry.configure(ModuleId.GOOGLE_LOGIN, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        registry.configure(ModuleId.EMAIL, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)
        registry.configure(ModuleId.DISCORD, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
        registry.startReporting()
        assertThat(state(ModuleId.GOOGLE_LOGIN).runtime).isEqualTo(RuntimeState.UNKNOWN)
        assertThat(events).containsExactly(ModuleStartupSummary(registry.snapshot()))
        registry.startReporting()
        assertThat(events).hasSize(1)
        registry.observe(ModuleId.EMAIL, RuntimeState.UP, RuntimeReason.SUCCEEDED)
        assertThat(state(ModuleId.EMAIL).runtime).isEqualTo(RuntimeState.UNKNOWN)
        now.advance()
        registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.UP, RuntimeReason.SUCCEEDED)
        val success = state(ModuleId.GOOGLE_LOGIN).lastSuccessAt
        now.advance()
        registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
        val bad = state(ModuleId.GOOGLE_LOGIN)
        now.advance()
        registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.DOWN, RuntimeReason.PROVIDER_UNAVAILABLE)
        assertThat(state(ModuleId.GOOGLE_LOGIN).changedAt).isEqualTo(bad.changedAt)
        assertThat(state(ModuleId.GOOGLE_LOGIN).lastCheckedAt).isAfter(bad.lastCheckedAt)
        assertThat(state(ModuleId.GOOGLE_LOGIN).lastSuccessAt).isEqualTo(success)
        now.advance()
        registry.observe(ModuleId.GOOGLE_LOGIN, RuntimeState.UP, RuntimeReason.SUCCEEDED)
        assertThat(events).containsExactly(
            events.first() as ModuleStartupSummary,
            ModuleTransition(ModuleId.GOOGLE_LOGIN, false, false),
            ModuleTransition(ModuleId.GOOGLE_LOGIN, true, false),
        )
        assertThat(state(ModuleId.GOOGLE_LOGIN).lastSuccessAt).isEqualTo(now.instant())
    }

    @Test
    fun `a candidate process cannot replace the active instance snapshot`() {
        registry.configure(ModuleId.EMAIL, ConfigurationState.VALID, ConfigurationReason.VALIDATED)
        registry.observe(ModuleId.EMAIL, RuntimeState.UP, RuntimeReason.SUCCEEDED)
        val candidateEvents = mutableListOf<Any>()
        val candidate = ModuleStatusRegistry(StorageClock(now), ApplicationEventPublisher { candidateEvents.add(it) })
        candidate.configure(ModuleId.EMAIL, ConfigurationState.INVALID, ConfigurationReason.INVALID_SETTING)
        assertThat(candidate.snapshot().instanceId).isNotEqualTo(registry.snapshot().instanceId)
        assertThat(state(ModuleId.EMAIL).runtime).isEqualTo(RuntimeState.UP)
        assertThat(candidate.snapshot().modules.size).isEqualTo(ModuleId.entries.size)
        registry.startReporting()
        candidate.startReporting()
        candidate.startReporting()
        assertThat(events).containsExactly(ModuleStartupSummary(registry.snapshot()))
        assertThat(candidateEvents).containsExactly(ModuleStartupSummary(candidate.snapshot()))
        for (module in ModuleId.entries) {
            assertThat(ErrorAlertKind.valueOf("MODULE_${module.name}_UNAVAILABLE").name.length).isLessThanOrEqualTo(64)
            assertThat(ErrorAlertKind.valueOf("MODULE_${module.name}_RECOVERED").name.length).isLessThanOrEqualTo(64)
        }
    }

    @Test
    fun `FCM malformed or missing credentials are not a live provider check`() {
        val missing = FcmPushTransport(MockEnvironment(), registry)
        assertThat(missing.available).isFalse()
        assertThat(state(ModuleId.FCM).configuration).isEqualTo(ConfigurationState.MISSING)
        val invalid =
            FcmPushTransport(
                MockEnvironment()
                    .withProperty("TRING_FCM_PROJECT_ID", "invalid/path")
                    .withProperty("GOOGLE_APPLICATION_CREDENTIALS", "not-a-real-file"),
                registry,
            )
        assertThat(invalid.available).isFalse()
        assertThat(state(ModuleId.FCM).configuration).isEqualTo(ConfigurationState.INVALID)
        assertThat(state(ModuleId.FCM).runtime).isEqualTo(RuntimeState.UNKNOWN)
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `startup logs each module once even if publishing fails`(output: CapturedOutput) {
        val unavailable = ModuleStatusRegistry(StorageClock(now), ApplicationEventPublisher { error("synthetic secret") })
        unavailable.configure(ModuleId.DISCORD, ConfigurationState.MISSING, ConfigurationReason.MISSING_SETTING)
        unavailable.configure(ModuleId.EMAIL, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)
        unavailable.startReporting()
        unavailable.startReporting()
        val instance = unavailable.snapshot().instanceId
        for (module in ModuleId.entries) {
            assertThat(output.all).containsOnlyOnce("Module startup status (instance $instance): $module:")
        }
        assertThat(output.all).contains("DISCORD: MISSING/MISSING_SETTING", "EMAIL: DISABLED/INTENTIONALLY_DISABLED")
        assertThat(output.all).doesNotContain("synthetic secret")
    }

    @Test
    fun `startup groups classify every configuration and runtime combination conservatively`() {
        for (configuration in ConfigurationState.entries) {
            for (runtime in RuntimeState.entries) {
                val snapshot = ModuleSnapshot(ModuleId.EMAIL, configuration = configuration, runtime = runtime)
                val expected =
                    when {
                        configuration == ConfigurationState.MISSING || configuration == ConfigurationState.INVALID -> "🟡 설정 오류"
                        runtime == RuntimeState.DOWN -> "🔴 동작 오류"
                        configuration == ConfigurationState.DISABLED -> "⚪ 비활성"
                        configuration == ConfigurationState.UNCHECKED -> "🟣 검증 대기"
                        runtime == RuntimeState.UP -> "🟢 정상"
                        else -> "🔵 설정 검증됨"
                    }
                val content = ModuleStartupSummary(ModuleStatusView(UUID(0, 1), listOf(snapshot))).discordContent()
                assertThat(content.lines()).hasSize(2)
                assertThat(content).contains("$expected 1: EMAIL")
            }
        }
    }

    @Test
    fun `disabled reasons are distinguished without verbose healthy reasons`() {
        registry.configure(ModuleId.GOOGLE_REVOCATION, ConfigurationState.DISABLED, ConfigurationReason.CLIENT_MANAGED)
        registry.configure(ModuleId.NAVER_REVOCATION, ConfigurationState.DISABLED, ConfigurationReason.UNSUPPORTED)
        registry.configure(ModuleId.EMAIL, ConfigurationState.DISABLED, ConfigurationReason.INTENTIONALLY_DISABLED)
        val content = ModuleStartupSummary(registry.snapshot()).discordContent()
        assertThat(content).contains(
            "⚪ 비활성 3: GOOGLE_REVOCATION (CLIENT_MANAGED), NAVER_REVOCATION (UNSUPPORTED), EMAIL",
            "🟣 검증 대기 13:",
        )
        assertThat(content).doesNotContain("INTENTIONALLY_DISABLED", "🟢")
    }

    private fun state(module: ModuleId) = registry.snapshot().modules.single { it.module == module }

    private class MutableClock : Clock() {
        private var value = Instant.parse("2027-01-01T00:00:00Z")

        fun advance() {
            value = value.plusSeconds(1)
        }

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = value
    }
}
