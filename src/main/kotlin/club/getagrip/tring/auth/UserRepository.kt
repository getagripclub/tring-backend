package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.util.UUID

data class StoredUser(
    val id: UUID,
    val email: String?,
    val nickname: String?,
    val createdAt: Instant,
) {
    override fun toString(): String = "StoredUser([redacted])"
}

@Repository
class UserRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun findById(id: UUID): StoredUser? = find(id, lock = false)

    // Serialize login, device counting, refresh rotation and family revocation without blocking FK key-share locks.
    fun lockById(id: UUID): StoredUser? = find(id, lock = true)

    private fun find(
        id: UUID,
        lock: Boolean,
    ): StoredUser? =
        jdbc
            .sql(
                """
                SELECT id, email, nickname, created_at
                FROM app_user
                WHERE id = :id
                ${if (lock) "FOR NO KEY UPDATE" else ""}
                """.trimIndent(),
            ).param("id", id)
            .query { rs, _ -> rs.toUser() }
            .optional()
            .orElse(null)

    fun deleteCurrentAccount(): Int = jdbc.sql("SELECT delete_current_account()").query(Int::class.java).single()

    fun insert(user: StoredUser) {
        jdbc
            .sql(
                """
                INSERT INTO app_user (id, email, nickname, created_at)
                VALUES (:id, :email, :nickname, :createdAt)
                """.trimIndent(),
            ).param("id", user.id)
            .param("email", user.email, Types.VARCHAR)
            .param("nickname", user.nickname, Types.VARCHAR)
            .param("createdAt", instants.bind(user.createdAt))
            .update()
    }

    fun updateProfile(
        id: UUID,
        email: String?,
        nickname: String?,
    ) {
        jdbc
            .sql(
                """
                UPDATE app_user
                SET email = :email, nickname = :nickname
                WHERE id = :id
                """.trimIndent(),
            ).param("email", email, Types.VARCHAR)
            .param("nickname", nickname, Types.VARCHAR)
            .param("id", id)
            .update()
    }

    private fun ResultSet.toUser(): StoredUser =
        StoredUser(
            id = getObject("id", UUID::class.java),
            email = getString("email"),
            nickname = getString("nickname"),
            createdAt = utcInstant("created_at"),
        )
}
