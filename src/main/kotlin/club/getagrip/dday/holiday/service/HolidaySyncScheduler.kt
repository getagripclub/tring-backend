package club.getagrip.dday.holiday.service

import club.getagrip.dday.holiday.config.HolidayProperties
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class HolidaySyncScheduler(
    private val syncService: HolidaySyncService,
    private val properties: HolidayProperties,
) {
    @Scheduled(cron = "\${dday.holidays.sync-cron:0 0 0 * * *}", zone = "Asia/Seoul")
    fun syncUpcomingYears() {
        if (!properties.syncEnabled()) {
            log.warn("Skipping Korean holiday sync because DATA_GO_KR_SERVICE_KEY is not set")
            return
        }
        try {
            syncService.syncUpcomingYears()
        } catch (ex: Exception) {
            log.error("Korean holiday sync failed", ex)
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
