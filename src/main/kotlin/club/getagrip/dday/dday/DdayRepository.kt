package club.getagrip.dday.dday

import club.getagrip.dday.time.StoredInstants
import club.getagrip.dday.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class StoredDday(
    val id: UUID,
    val userId: UUID,
    val name: String,
    val date: LocalDate,
    val createdAt: Instant,
    val updatedAt: Instant,
    val startDate: LocalDate? = null,
    val repeat: DdayRepeat = DdayRepeat.NONE,
    val hidden: Boolean = false,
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
                INSERT INTO dday (id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule, hidden)
                VALUES (:id, :userId, :name, :targetDate, :createdAt, :updatedAt, :startDate, :repeat, :hidden)
                """.trimIndent(),
            ).param("id", dday.id)
            .param("userId", dday.userId)
            .param("name", dday.name)
            .param("targetDate", dday.date)
            .param("startDate", dday.startDate, Types.DATE)
            .param("repeat", dday.repeat.name)
            .param("hidden", dday.hidden)
            .param("createdAt", instants.bind(dday.createdAt))
            .param("updatedAt", instants.bind(dday.updatedAt))
            .update()
    }

    fun findOwned(
        id: UUID,
        userId: UUID,
    ): StoredDday? =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule, hidden
                FROM dday
                WHERE id = :id AND user_id = :userId
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .query { rs, _ -> rs.toDday() }
            .optional()
            .orElse(null)

    internal fun countOwned(
        userId: UUID,
        hidden: Boolean?,
        tagId: UUID? = null,
    ): Long =
        jdbc
            .sql("SELECT COUNT(*) FROM dday WHERE user_id = :userId AND $VISIBILITY_FILTER" + tagFilter(tagId))
            .param("userId", userId)
            .param("hiddenFilter", hidden, Types.BOOLEAN)
            .bindTag(tagId)
            .query(Long::class.java)
            .single()

    internal fun listOwned(
        userId: UUID,
        sort: List<DdayOrder>,
        limit: Int,
        offset: Long,
        hidden: Boolean?,
        tagId: UUID? = null,
    ): List<StoredDday> {
        val orderBy = ddayOrderBy(sort)
        return jdbc
            .sql(
                """
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule, hidden
                FROM dday
                WHERE user_id = :userId
                  AND $VISIBILITY_FILTER${tagFilter(tagId)}
                ORDER BY $orderBy
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            ).param("userId", userId)
            .param("hiddenFilter", hidden, Types.BOOLEAN)
            .bindTag(tagId)
            .param("limit", limit)
            .param("offset", offset)
            .query { rs, _ -> rs.toDday() }
            .list()
    }

    fun listOwnedBetween(
        userId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDday> =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule, hidden
                FROM dday
                WHERE user_id = :userId
                  AND NOT hidden
                  AND (target_date >= :from OR repeat_rule <> 'NONE')
                  AND COALESCE(start_date, target_date) <= :to
                ORDER BY target_date ASC, created_at ASC, id ASC
                """.trimIndent(),
            ).param("userId", userId)
            .param("from", from)
            .param("to", to)
            .query { rs, _ -> rs.toDday() }
            .list()

    fun update(dday: StoredDday): Boolean {
        val rows =
            jdbc
                .sql(
                    """
                    UPDATE dday
                    SET name = :name, target_date = :targetDate, start_date = :startDate, repeat_rule = :repeat, hidden = :hidden, updated_at = :updatedAt
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", dday.id)
                .param("userId", dday.userId)
                .param("name", dday.name)
                .param("targetDate", dday.date)
                .param("startDate", dday.startDate, Types.DATE)
                .param("repeat", dday.repeat.name)
                .param("hidden", dday.hidden)
                .param("updatedAt", instants.bind(dday.updatedAt))
                .update()
        return rows == 1
    }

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

    private fun tagFilter(tagId: UUID?): String =
        if (tagId == null) {
            ""
        } else {
            " AND EXISTS (SELECT 1 FROM dday_tag_assignment a " +
                "WHERE a.user_id = dday.user_id AND a.dday_id = dday.id AND a.tag_id = :tagId)"
        }

    private fun JdbcClient.StatementSpec.bindTag(tagId: UUID?): JdbcClient.StatementSpec =
        if (tagId == null) this else param("tagId", tagId)

    private fun ResultSet.toDday(): StoredDday =
        StoredDday(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            name = getString("name"),
            date = getObject("target_date", LocalDate::class.java),
            createdAt = utcInstant("created_at"),
            updatedAt = utcInstant("updated_at"),
            startDate = getObject("start_date", LocalDate::class.java),
            repeat = DdayRepeat.valueOf(getString("repeat_rule")),
            hidden = getBoolean("hidden"),
        )

    private companion object {
        const val VISIBILITY_FILTER = "(:hiddenFilter IS NULL OR hidden = :hiddenFilter)"
    }
}
