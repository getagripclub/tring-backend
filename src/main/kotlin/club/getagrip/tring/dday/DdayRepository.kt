package club.getagrip.tring.dday

import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class StoredDday(
    val id: UUID,
    val userId: UUID,
    val name: String,
    val nameFormat: Int,
    val date: LocalDate,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    override fun toString(): String = "StoredDday([redacted])"
}

@Repository
class DdayRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun insert(dday: StoredDday) {
        jdbc
            .sql(
                """
                INSERT INTO dday (id, user_id, name, name_format, target_date, created_at, updated_at)
                VALUES (:id, :userId, :name, :nameFormat, :targetDate, :createdAt, :updatedAt)
                """.trimIndent(),
            ).param("id", dday.id)
            .param("userId", dday.userId)
            .param("name", dday.name)
            .param("nameFormat", dday.nameFormat)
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
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at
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
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at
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
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at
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
                    SET name = :name, name_format = :nameFormat, target_date = :targetDate, updated_at = :updatedAt
                    WHERE id = :id AND user_id = :userId
                    """.trimIndent(),
                ).param("id", dday.id)
                .param("userId", dday.userId)
                .param("name", dday.name)
                .param("nameFormat", dday.nameFormat)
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

    internal fun lockLegacyNames(limit: Int): List<StoredDday> =
        jdbc
            .sql(
                """
                SELECT id, user_id, name, name_format, target_date, created_at, updated_at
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

    private fun ResultSet.toDday(): StoredDday =
        StoredDday(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            name = getString("name"),
            nameFormat = getInt("name_format"),
            date = getObject("target_date", LocalDate::class.java),
            createdAt = utcInstant("created_at"),
            updatedAt = utcInstant("updated_at"),
        )
}
