package club.getagrip.dday

import club.getagrip.dday.auth.ApiDocsProperties
import club.getagrip.dday.auth.AuthProperties
import club.getagrip.dday.auth.OAuthProperties
import club.getagrip.dday.holiday.AdminProperties
import club.getagrip.dday.holiday.HolidayProperties
import club.getagrip.dday.time.TimeProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration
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
    runApplication<DdayApplication>(*args)
}
