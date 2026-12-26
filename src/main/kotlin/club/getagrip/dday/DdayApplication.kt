package club.getagrip.dday

import club.getagrip.dday.auth.ApiDocsProperties
import club.getagrip.dday.auth.AuthProperties
import club.getagrip.dday.auth.OAuthProperties
import club.getagrip.dday.database.DatabaseMigration
import club.getagrip.dday.holiday.AdminProperties
import club.getagrip.dday.holiday.HolidayProperties
import club.getagrip.dday.time.TimeProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import java.util.TimeZone

@SpringBootApplication(exclude = [UserDetailsServiceAutoConfiguration::class])
@EnableConfigurationProperties(
    HolidayProperties::class,
    AdminProperties::class,
    AuthProperties::class,
    OAuthProperties::class,
    ApiDocsProperties::class,
    TimeProperties::class,
)
class DdayApplication {
    companion object {
        init {
            // Before Spring reads the config. TimeConfig sets this again from app.time.storage-zone.
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        }
    }
}

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--migrate-db"))) {
        DatabaseMigration.run()
    } else {
        runApplication<DdayApplication>(*args) {
            addInitializers(
                ApplicationContextInitializer<ConfigurableApplicationContext> { context ->
                    val environment = context.environment
                    check(environment.getProperty("spring.flyway.enabled", Boolean::class.java, true) == true) {
                        "Runtime database validation cannot be disabled"
                    }
                    check(listOf("url", "user", "password").none { !environment.getProperty("spring.flyway.$it").isNullOrBlank() }) {
                        "Runtime Flyway must use the application datasource"
                    }
                },
            )
        }
    }
}
