package club.getagrip.dday.dday.repository

import club.getagrip.dday.common.time.StoredInstants
import club.getagrip.dday.common.time.utcInstant
import club.getagrip.dday.dday.domain.StoredDday
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID

data class OwnedDdayPage(
    val rows: List<StoredDday>,
    val total: Long,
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
                INSERT INTO dday (id, user_id, name, target_date, created_at, updated_at)
                VALUES (:id, :userId, :name, :targetDate, :createdAt, :updatedAt)
                """.trimIndent(),
            ).param("id", dday.id)
            .param("userId", dday.userId)
            .param("name", dday.name)
            .param("targetDate", dday.date)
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
                SELECT id, user_id, name, target_date, created_at, updated_at
                FROM dday
                WHERE id = :id AND user_id = :userId
                """.trimIndent(),
            ).param("id", id)
            .param("userId", userId)
            .query { rs, _ -> rs.toDday() }
            .optional()
            .orElse(null)

    internal fun listOwned(
        userId: UUID,
        orderBy: String,
        limit: Int,
        offset: Long,
    ): OwnedDdayPage {
        val rows =
            jdbc
                .sql(
                    """
                    SELECT d.id, d.user_id, d.name, d.target_date, d.created_at, d.updated_at, c.total_count
                    FROM (SELECT COUNT(*) AS total_count FROM dday WHERE user_id = :userId) c
                    LEFT JOIN (
                        SELECT id, user_id, name, target_date, created_at, updated_at
                        FROM dday
                        WHERE user_id = :userId
                        ORDER BY $orderBy
                        LIMIT :limit OFFSET :offset
                    ) d ON TRUE
                    """.trimIndent(),
                ).param("userId", userId)
                .param("limit", limit)
                .param("offset", offset)
                .query { rs, _ ->
                    val total = rs.getLong("total_count")
                    val id = rs.getObject("id", UUID::class.java)
                    total to if (id == null) null else rs.toDday()
                }.list()
        val total = rows.firstOrNull()?.first ?: 0L
        return OwnedDdayPage(rows.mapNotNull { it.second }, total)
    }

    fun listOwnedBetween(
        userId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<StoredDday> =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, target_date, created_at, updated_at
                FROM dday
                WHERE user_id = :userId
                  AND target_date BETWEEN :from AND :to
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
                    SET name = :name, target_date = :targetDate, updated_at = :updatedAt
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", dday.id)
                .param("userId", dday.userId)
                .param("name", dday.name)
                .param("targetDate", dday.date)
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
        )
}
