package club.getagrip.dday

import club.getagrip.dday.holiday.AdminProperties
import club.getagrip.dday.holiday.HolidayProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication

@SpringBootApplication
@EnableConfigurationProperties(HolidayProperties::class, AdminProperties::class)
class DdayApplication

fun main(args: Array<String>) {
    runApplication<DdayApplication>(*args)
}
