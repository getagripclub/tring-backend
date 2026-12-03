package club.getagrip.dday

import club.getagrip.dday.auth.config.ApiDocsProperties
import club.getagrip.dday.auth.config.AuthProperties
import club.getagrip.dday.auth.config.OAuthProperties
import club.getagrip.dday.common.config.TimeProperties
import club.getagrip.dday.holiday.config.AdminProperties
import club.getagrip.dday.holiday.config.HolidayProperties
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
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        }
    }
}

fun main(args: Array<String>) {
    runApplication<DdayApplication>(*args)
}
