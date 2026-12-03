package club.getagrip.dday.common.config

import club.getagrip.dday.common.time.ApiInstantModule
import club.getagrip.dday.common.time.StorageClock
import club.getagrip.dday.time.UtcTimestampMigration
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import java.util.TimeZone

@Configuration
class TimeConfig {
    @Bean
    fun storageClock(time: TimeProperties): StorageClock {
        if (!time.storageZone.isUtc()) {
            throw IllegalStateException("app.time.storage-zone must be a fixed UTC offset")
        }
        TimeZone.setDefault(TimeZone.getTimeZone(time.storageZone))
        return StorageClock.system(time.storageZone)
    }

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    fun apiInstantJson(time: TimeProperties): JsonMapperBuilderCustomizer =
        JsonMapperBuilderCustomizer { builder ->
            builder.defaultTimeZone(TimeZone.getTimeZone(time.storageZone))
            builder.addModule(ApiInstantModule(time.displayZone))
        }

    @Bean
    fun utcTimestampMigration(): FlywayConfigurationCustomizer =
        FlywayConfigurationCustomizer { configuration ->
            configuration.javaMigrations(UtcTimestampMigration())
        }
}
