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
                INSERT INTO dday (id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule)
                VALUES (:id, :userId, :name, :targetDate, :createdAt, :updatedAt, :startDate, :repeat)
                """.trimIndent(),
            ).param("id", dday.id)
            .param("userId", dday.userId)
            .param("name", dday.name)
            .param("targetDate", dday.date)
            .param("startDate", dday.startDate, Types.DATE)
            .param("repeat", dday.repeat.name)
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
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule
                FROM dday
                WHERE id = :id AND user_id = :userId
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .query { rs, _ -> rs.toDday() }
            .optional()
            .orElse(null)

    internal fun countOwned(userId: UUID): Long =
        jdbc
            .sql("SELECT COUNT(*) FROM dday WHERE user_id = :userId")
            .param("userId", userId)
            .query(Long::class.java)
            .single()

    internal fun listOwned(
        userId: UUID,
        sort: List<DdayOrder>,
        limit: Int,
        offset: Long,
    ): List<StoredDday> {
        val orderBy = ddayOrderBy(sort)
        return jdbc
            .sql(
                """
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule
                FROM dday
                WHERE user_id = :userId
                ORDER BY $orderBy
                LIMIT :limit OFFSET :offset
                """.trimIndent(),
            ).param("userId", userId)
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
                SELECT id, user_id, name, target_date, created_at, updated_at, start_date, repeat_rule
                FROM dday
                WHERE user_id = :userId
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
                    SET name = :name, target_date = :targetDate, start_date = :startDate, repeat_rule = :repeat, updated_at = :updatedAt
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", dday.id)
                .param("userId", dday.userId)
                .param("name", dday.name)
                .param("targetDate", dday.date)
                .param("startDate", dday.startDate, Types.DATE)
                .param("repeat", dday.repeat.name)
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
        )
}
