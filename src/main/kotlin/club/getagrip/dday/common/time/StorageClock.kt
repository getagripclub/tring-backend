package club.getagrip.dday.common.time

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class StorageClock(
    private val clock: Clock,
) {
    fun instant(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    fun asClock(): Clock = clock

    companion object {
        fun system(zone: ZoneId): StorageClock = StorageClock(Clock.system(zone))
    }
}
