package club.getagrip.tring.time

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Clock for instants stored and compared on the server.
 * It follows [TimeProperties.storageZone], which is UTC.
 * Instants are truncated to microseconds, the resolution of PostgreSQL `timestamptz` and of H2.
 * Korean calendar days use the `holidayClock` bean instead.
 */
class StorageClock(
    private val clock: Clock,
) {
    fun instant(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    fun asClock(): Clock = clock

    companion object {
        fun system(zone: ZoneId): StorageClock = StorageClock(Clock.system(zone))
    }
}
