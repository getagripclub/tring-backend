package club.getagrip.tring.dday

import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Types
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class StoredDday(
    val id: UUID,
    val userId: UUID,
    val name: String,
    val nameFormat: Int,
    val date: LocalDate,
    val createdAt: Instant,
    val updatedAt: Instant,
    val recurrence: DdayRecurrence? = null,
    val hidden: Boolean = false,
    val notificationEnabled: Boolean = false,
    val targetTime: LocalTime? = null,
) {
    override fun toString(): String = "StoredDday([redacted])"
}

internal data class NotificationCandidate(
    val id: UUID,
    val date: LocalDate,
    val recurrence: DdayRecurrence?,
    val time: LocalTime?,
)

@Repository
class DdayRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun insert(dday: StoredDday) {
        jdbc
            .sql(
                """
                INSERT INTO dday (id, user_id, name, name_format, target_date, created_at, updated_at,
                                  repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                                  repeat_month, repeat_start, repeat_end, notification_enabled, target_time)
                VALUES (:id, :userId, :name, :nameFormat, :targetDate, :createdAt, :updatedAt,
                        :frequency, :interval, :weekdays, :day, :ordinal, :weekday, :month, :start, :end, :notificationEnabled, :targetTime)
                """.trimIndent(),
            ).param("id", dday.id)
            .param("userId", dday.userId)
            .param("name", dday.name)
            .param("nameFormat", dday.nameFormat)
            .param("targetDate", dday.date)
            .param("createdAt", instants.bind(dday.createdAt))
            .param("updatedAt", instants.bind(dday.updatedAt))
            .bindRecurrence(dday.recurrence)
            .param("notificationEnabled", dday.notificationEnabled)
            .param("targetTime", dday.targetTime, Types.TIME)
            .update()
    }

    fun findOwned(
        id: UUID,
        userId: UUID,
        lock: Boolean = false,
    ): StoredDday? =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at, hidden, notification_enabled, target_time,
                       repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                       repeat_month, repeat_start, repeat_end
                FROM dday
                WHERE id = :id AND user_id = :userId
                ${if (lock) "FOR UPDATE" else ""}
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .query { rs, _ -> rs.toDday() }
            .optional()
            .orElse(null)

    internal fun countOwned(
        userId: UUID,
        visibility: DdayVisibility,
        tagId: UUID? = null,
    ): Long =
        jdbc
            .sql("SELECT COUNT(*) FROM dday WHERE user_id = :userId ${visibility.sqlFilter} ${tagFilter(tagId)}")
            .param("userId", userId)
            .bindTagId(tagId)
            .query(Long::class.java)
            .single()

    internal fun listOwned(
        userId: UUID,
        sort: List<DdayOrder>,
        limit: Int,
        offset: Long,
        visibility: DdayVisibility,
        tagId: UUID? = null,
    ): List<StoredDday> {
        val orderBy = ddayOrderBy(sort)
        return jdbc
            .sql(
                """
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at, hidden, notification_enabled, target_time,
                       repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                       repeat_month, repeat_start, repeat_end
                FROM dday
                WHERE user_id = :userId ${visibility.sqlFilter} ${tagFilter(tagId)}
                ORDER BY $orderBy
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            ).param("userId", userId)
            .bindTagId(tagId)
            .param("limit", limit)
            .param("offset", offset)
            .query { rs, _ -> rs.toDday() }
            .list()
    }

    // EXISTS keeps one row per D-Day even when it has multiple assignments.
    private fun tagFilter(tagId: UUID?): String =
        if (tagId == null) {
            ""
        } else {
            """
            AND EXISTS (
                SELECT 1 FROM dday_tag_assignment a
                WHERE a.user_id = dday.user_id AND a.dday_id = dday.id AND a.tag_id = :tagId
            )
            """.trimIndent()
        }

    private fun JdbcClient.StatementSpec.bindTagId(tagId: UUID?): JdbcClient.StatementSpec =
        if (tagId == null) this else param("tagId", tagId)

    fun listOwnedBetween(
        userId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDday> = listOwnedBetween(userId, from, to, notificationsOnly = false)

    internal fun listNotifiableOwnedBetween(
        userId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDday> = listOwnedBetween(userId, from, to, notificationsOnly = true)

    private fun listOwnedBetween(
        userId: UUID,
        from: LocalDate,
        to: LocalDate,
        notificationsOnly: Boolean,
    ): List<StoredDday> =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at, hidden, notification_enabled, target_time,
                       repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                       repeat_month, repeat_start, repeat_end
                FROM dday
                WHERE user_id = :userId
                  AND ${if (notificationsOnly) "notification_enabled" else "NOT hidden"}
                  AND ((repeat_frequency IS NULL AND target_date BETWEEN :from AND :to)
                    OR (repeat_frequency IS NOT NULL
                        AND (repeat_start IS NULL OR repeat_start <= :to)
                        AND (repeat_end IS NULL OR repeat_end >= :from)))
                ORDER BY target_date ASC, created_at ASC, id ASC
                """.trimIndent(),
            ).param("userId", userId)
            .param("from", from)
            .param("to", to)
            .query { rs, _ -> rs.toDday() }
            .list()

    internal fun notificationCandidate(
        userId: UUID,
        id: UUID,
        lock: Boolean = false,
    ): NotificationCandidate? =
        jdbc
            .sql(
                """
                SELECT id, target_date, target_time,
                       repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                       repeat_month, repeat_start, repeat_end
                FROM dday
                WHERE user_id = :userId AND id = :id AND notification_enabled
                ${if (lock) "FOR UPDATE" else ""}
                """.trimIndent(),
            ).param("userId", userId)
            .param("id", id)
            .query {
                rs,
                _,
                ->
                NotificationCandidate(
                    rs.getObject("id", UUID::class.java),
                    rs.getObject("target_date", LocalDate::class.java),
                    rs.toRecurrence(),
                    rs.getObject("target_time", LocalTime::class.java),
                )
            }.optional()
            .orElse(null)

    fun update(
        dday: StoredDday,
        recurrenceSpecified: Boolean,
    ): Boolean {
        val recurrenceUpdate =
            if (recurrenceSpecified) {
                """
                , repeat_frequency = :frequency, repeat_interval = :interval, repeat_weekdays = :weekdays,
                repeat_day = :day, repeat_ordinal = :ordinal, repeat_weekday = :weekday,
                repeat_month = :month, repeat_start = :start, repeat_end = :end
                """.trimIndent()
            } else {
                ""
            }
        val statement =
            jdbc
                .sql(
                    """
                    UPDATE dday
                    SET name = :name, name_format = :nameFormat, target_date = :targetDate, updated_at = :updatedAt,
                        notification_enabled = :notificationEnabled, target_time = :targetTime
                    $recurrenceUpdate
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", dday.id)
                .param("userId", dday.userId)
                .param("name", dday.name)
                .param("nameFormat", dday.nameFormat)
                .param("targetDate", dday.date)
                .param("updatedAt", instants.bind(dday.updatedAt))
        statement.param("notificationEnabled", dday.notificationEnabled).param("targetTime", dday.targetTime, Types.TIME)
        return (if (recurrenceSpecified) statement.bindRecurrence(dday.recurrence) else statement).update() == 1
    }

    fun lockOwnedHidden(
        id: UUID,
        userId: UUID,
    ): Boolean? =
        jdbc
            .sql("SELECT hidden FROM dday WHERE id = :id AND user_id = :userId FOR UPDATE")
            .param("id", id)
            .param("userId", userId)
            .query(Boolean::class.java)
            .optional()
            .orElse(null)

    fun updateHidden(
        id: UUID,
        userId: UUID,
        hidden: Boolean,
        updatedAt: Instant,
    ): Boolean =
        jdbc
            .sql("UPDATE dday SET hidden = :hidden, updated_at = :updatedAt WHERE id = :id AND user_id = :userId")
            .param("id", id)
            .param("userId", userId)
            .param("hidden", hidden)
            .param("updatedAt", instants.bind(updatedAt))
            .update() == 1

    fun deleteOwned(
        id: UUID,
        userId: UUID,
    ): Boolean {
        val rows =
            jdbc
                .sql(
                    """
                    DELETE FROM dday
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", id)
                .param("userId", userId)
                .update()
        return rows == 1
    }

    internal fun lockLegacyNames(limit: Int): List<StoredDday> =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at, hidden, notification_enabled, target_time,
                       repeat_frequency, repeat_interval, repeat_weekdays, repeat_day, repeat_ordinal, repeat_weekday,
                       repeat_month, repeat_start, repeat_end
                FROM dday WHERE name_format = 0
                ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED
                """.trimIndent(),
            ).param("limit", limit)
            .query { rs, _ -> rs.toDday() }
            .list()

    internal fun replaceLegacyName(
        id: UUID,
        ciphertext: String,
    ): Boolean =
        jdbc
            .sql("UPDATE dday SET name = :ciphertext, name_format = 1 WHERE id = :id AND name_format = 0")
            .param("ciphertext", ciphertext)
            .param("id", id)
            .update() == 1

    private fun JdbcClient.StatementSpec.bindRecurrence(rule: DdayRecurrence?): JdbcClient.StatementSpec =
        param("frequency", rule?.frequency?.name, Types.VARCHAR)
            .param("interval", rule?.interval, Types.SMALLINT)
            .param("weekdays", rule?.weekdays?.sumOf { 1 shl (it.value - 1) }, Types.SMALLINT)
            .param("day", rule?.dayOfMonth, Types.SMALLINT)
            .param("ordinal", rule?.ordinal, Types.SMALLINT)
            .param("weekday", rule?.weekday?.value, Types.SMALLINT)
            .param("month", rule?.month, Types.SMALLINT)
            .param("start", rule?.startDate, Types.DATE)
            .param("end", rule?.endDate, Types.DATE)

    private fun ResultSet.intOrNull(column: String): Int? = getInt(column).let { if (wasNull()) null else it }

    private fun ResultSet.toRecurrence(): DdayRecurrence? {
        val frequency = getString("repeat_frequency") ?: return null
        val mask = intOrNull("repeat_weekdays")
        return DdayRecurrence(
            frequency = RecurrenceFrequency.valueOf(frequency),
            interval = intOrNull("repeat_interval"),
            weekdays = mask?.let { bits -> DayOfWeek.entries.filter { bits and (1 shl (it.value - 1)) != 0 }.toSet() },
            dayOfMonth = intOrNull("repeat_day"),
            ordinal = intOrNull("repeat_ordinal"),
            weekday = intOrNull("repeat_weekday")?.let(DayOfWeek::of),
            month = intOrNull("repeat_month"),
            startDate = getObject("repeat_start", LocalDate::class.java),
            endDate = getObject("repeat_end", LocalDate::class.java),
        )
    }

    private fun ResultSet.toDday(): StoredDday =
        StoredDday(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            name = getString("name"),
            nameFormat = getInt("name_format"),
            date = getObject("target_date", LocalDate::class.java),
            createdAt = utcInstant("created_at"),
            updatedAt = utcInstant("updated_at"),
            recurrence = toRecurrence(),
            hidden = getBoolean("hidden"),
            notificationEnabled = getBoolean("notification_enabled"),
            targetTime = getObject("target_time", LocalTime::class.java),
        )
}
