package club.getagrip.tring

import club.getagrip.tring.auth.ApiDocsProperties
import club.getagrip.tring.auth.AuthProperties
import club.getagrip.tring.auth.OAuthProperties
import club.getagrip.tring.database.DatabaseMigration
import club.getagrip.tring.database.ReviewedSqlMigration
import club.getagrip.tring.holiday.AdminProperties
import club.getagrip.tring.holiday.HolidayProperties
import club.getagrip.tring.time.TimeProperties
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
class TringApplication {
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
    } else if (args.firstOrNull() == "--migrate-reviewed-sql") {
        require(args.size == 4) { "Reviewed SQL migration requires directory, source and target versions" }
        ReviewedSqlMigration.run(args[1], args[2], args[3])
    } else {
        runApplication<TringApplication>(*args) {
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
