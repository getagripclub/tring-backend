package club.getagrip.tring

import club.getagrip.tring.auth.ApiDocsProperties
import club.getagrip.tring.auth.AuthProperties
import club.getagrip.tring.auth.OAuthProperties
import club.getagrip.tring.holiday.AdminProperties
import club.getagrip.tring.holiday.HolidayProperties
import club.getagrip.tring.time.TimeProperties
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
class TringApplication {
    companion object {
        init {
            // Before Spring reads the config. TimeConfig sets this again from app.time.storage-zone.
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        }
    }
}

fun main(args: Array<String>) {
    runApplication<TringApplication>(*args)
}
