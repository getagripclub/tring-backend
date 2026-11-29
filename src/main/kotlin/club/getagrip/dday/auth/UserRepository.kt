package club.getagrip.dday.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

data class StoredUser(
    val id: UUID,
    val email: String,
    val passwordHash: String,
    val createdAt: Instant,
)

@Repository
class UserRepository(
    private val jdbc: JdbcClient,
) {
    fun findByEmail(email: String): StoredUser? =
        jdbc
            .sql(
                """
                SELECT id, email, password_hash, created_at
                FROM app_user
                WHERE email = :email
                """.trimIndent(),
            ).param("email", email)
            .query { rs, _ -> rs.toUser() }
            .optional()
            .orElse(null)

    fun findById(id: UUID): StoredUser? =
        jdbc
            .sql(
                """
                SELECT id, email, password_hash, created_at
                FROM app_user
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .query { rs, _ -> rs.toUser() }
            .optional()
            .orElse(null)

    fun insert(user: StoredUser) {
        jdbc
            .sql(
                """
                INSERT INTO app_user (id, email, password_hash, created_at)
                VALUES (:id, :email, :passwordHash, :createdAt)
                """.trimIndent(),
            ).param("id", user.id)
            .param("email", user.email)
            .param("passwordHash", user.passwordHash)
            .param("createdAt", user.createdAt.toEpochMilli())
            .update()
    }

    private fun ResultSet.toUser(): StoredUser =
        StoredUser(
            id = getObject("id", UUID::class.java),
            email = getString("email"),
            passwordHash = getString("password_hash"),
            createdAt = Instant.ofEpochMilli(getLong("created_at")),
        )
}
