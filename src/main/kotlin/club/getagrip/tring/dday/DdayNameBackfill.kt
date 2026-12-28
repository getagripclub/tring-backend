package club.getagrip.tring.dday

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import club.getagrip.tring.crypto.DdayNameCrypto
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class DdayNameBackfillService(
    private val ddays: DdayRepository,
    private val crypto: DdayNameCrypto,
) {
    /** Each batch commits atomically. Row locking prevents overwriting concurrent edits. */
    @Transactional
    fun migrateBatch(): Int {
        val rows = ddays.lockLegacyNames(100)
        for (row in rows) {
            val ciphertext = crypto.encrypt(row.userId, row.id, row.name)
            check(crypto.decrypt(row.userId, row.id, ciphertext) == row.name)
            check(ddays.replaceLegacyName(row.id, ciphertext))
        }
        return rows.size
    }
}

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "tring.crypto", name = ["backfill-enabled"], havingValue = "true")
class DdayNameBackfillScheduling

@Component
@ConditionalOnProperty(prefix = "tring.crypto", name = ["backfill-enabled"], havingValue = "true")
class DdayNameBackfill(
    private val service: DdayNameBackfillService,
    private val alerts: DiscordErrorAlerts,
) {
    @Scheduled(fixedDelay = 5_000)
    fun migrate() {
        try {
            val count = service.migrateBatch()
            if (count > 0) log.info("Migrated {} legacy D-Day names", count)
        } catch (_: Exception) {
            // A failed transaction can contain the rejected row or SQL bind parameters.
            log.error("D-Day name migration failed; the batch was rolled back")
            alerts.notify(ErrorAlertKind.DDAY_NAME_BACKFILL)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(DdayNameBackfill::class.java)
    }
}
