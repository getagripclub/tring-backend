package club.getagrip.tring.holiday

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import club.getagrip.tring.status.ModuleId
import club.getagrip.tring.status.ModuleStatusRegistry
import club.getagrip.tring.status.RuntimeReason
import club.getagrip.tring.status.RuntimeState
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class HolidaySyncScheduler(
    private val syncService: HolidaySyncService,
    private val alerts: DiscordErrorAlerts,
    private val properties: HolidayProperties,
    private val moduleStatus: ModuleStatusRegistry? = null,
) {
    @Scheduled(cron = "\${tring.holidays.sync-cron:0 0 0 * * *}", zone = "Asia/Seoul")
    fun syncUpcomingYears() {
        if (!properties.syncEnabled()) {
            log.warn("Skipping Korean holiday sync because DATA_GO_KR_SERVICE_KEY is not set")
            return
        }
        try {
            if (syncService.syncUpcomingYears().any { it.status == HolidaySyncStatus.FAILED }) {
                if (moduleStatus == null) alerts.notify(ErrorAlertKind.HOLIDAY_SYNC)
            }
        } catch (ex: Exception) {
            log.error("Korean holiday sync failed ({})", ex.javaClass.simpleName)
            if (moduleStatus == null) {
                alerts.notify(ErrorAlertKind.HOLIDAY_SYNC)
            } else {
                moduleStatus.observe(ModuleId.HOLIDAY_SYNC, RuntimeState.DOWN, RuntimeReason.OPERATION_FAILED)
            }
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(HolidaySyncScheduler::class.java)
    }
}

@Component
class HolidaySyncAvailability(
    private val properties: HolidayProperties,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        if (!properties.syncEnabled()) {
            log.warn("DATA_GO_KR_SERVICE_KEY is not set; Korean holiday sync is disabled")
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(HolidaySyncAvailability::class.java)
    }
}
