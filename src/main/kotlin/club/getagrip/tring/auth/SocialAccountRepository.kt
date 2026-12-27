package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

data class StoredSocialAccount(
    val id: UUID,
    val userId: UUID,
    val provider: String,
    val providerUserId: String,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    override fun toString(): String = "StoredSocialAccount([redacted])"
}

@Repository
class SocialAccountRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun find(
        provider: OAuthProvider,
        providerUserId: String,
    ): StoredSocialAccount? =
        jdbc
            .sql(
                """
                SELECT id, user_id, provider, provider_user_id, created_at, updated_at
                FROM social_account
                WHERE provider = :provider AND provider_user_id = :providerUserId
                """.trimIndent(),
            ).param("provider", provider.path)
            .param("providerUserId", providerUserId)
            .query { rs, _ -> rs.toAccount() }
            .optional()
            .orElse(null)

    fun insert(account: StoredSocialAccount) {
        jdbc
            .sql(
                """
                INSERT INTO social_account (
                    id, user_id, provider, provider_user_id, created_at, updated_at
                )
                VALUES (
                    :id, :userId, :provider, :providerUserId, :createdAt, :updatedAt
                )
                """.trimIndent(),
            ).param("id", account.id)
            .param("userId", account.userId)
            .param("provider", account.provider)
            .param("providerUserId", account.providerUserId)
            .param("createdAt", instants.bind(account.createdAt))
            .param("updatedAt", instants.bind(account.updatedAt))
            .update()
    }

    fun touch(
        id: UUID,
        updatedAt: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE social_account
                SET updated_at = :updatedAt
                WHERE id = :id
                """.trimIndent(),
            ).param("updatedAt", instants.bind(updatedAt))
            .param("id", id)
            .update()
    }

    private fun ResultSet.toAccount(): StoredSocialAccount =
        StoredSocialAccount(
            id = getObject("id", UUID::class.java),
            userId = getObject("user_id", UUID::class.java),
            provider = getString("provider"),
            providerUserId = getString("provider_user_id"),
            createdAt = utcInstant("created_at"),
            updatedAt = utcInstant("updated_at"),
        )
}
