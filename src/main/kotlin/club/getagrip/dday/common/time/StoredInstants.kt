package club.getagrip.dday.common.time

import club.getagrip.dday.common.config.TimeProperties
import org.springframework.stereotype.Component
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

@Component
class StoredInstants(
    private val time: TimeProperties,
) {
    fun bind(instant: Instant): OffsetDateTime = instant.truncatedTo(ChronoUnit.MICROS).atZone(time.storageZone).toOffsetDateTime()
}

internal fun ResultSet.utcInstant(column: String): Instant = utcInstantOrNull(column) ?: throw SQLException("column $column is null")

internal fun ResultSet.utcInstantOrNull(column: String): Instant? = getObject(column, OffsetDateTime::class.java)?.toInstant()
