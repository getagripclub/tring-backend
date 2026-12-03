package club.getagrip.dday.auth.repository

import club.getagrip.dday.auth.domain.OAuthProvider
import club.getagrip.dday.auth.domain.StoredSocialAccount
import club.getagrip.dday.auth.domain.StoredUser
import club.getagrip.dday.common.time.StoredInstants
import club.getagrip.dday.common.time.utcInstant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

data class LinkedSocialAccount(
    val account: StoredSocialAccount,
    val user: StoredUser,
)

@Repository
class SocialAccountRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun findWithUser(
        provider: OAuthProvider,
        providerUserId: String,
    ): LinkedSocialAccount? =
        jdbc
            .sql(
                """
                SELECT
                    s.id, s.user_id, s.provider, s.provider_user_id, s.created_at, s.updated_at,
                    u.email, u.nickname, u.created_at AS user_created_at
                FROM social_account s
                JOIN app_user u ON u.id = s.user_id
                WHERE s.provider = :provider AND s.provider_user_id = :providerUserId
                """.trimIndent(),
            ).param("provider", provider.path)
            .param("providerUserId", providerUserId)
            .query { rs, _ -> rs.toLinked() }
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

    private fun ResultSet.toLinked(): LinkedSocialAccount =
        LinkedSocialAccount(
            account = toAccount(),
            user =
                StoredUser(
                    id = getObject("user_id", UUID::class.java),
                    email = getString("email"),
                    nickname = getString("nickname"),
                    createdAt = utcInstant("user_created_at"),
                ),
        )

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
