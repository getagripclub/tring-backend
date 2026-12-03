package club.getagrip.dday.auth.repository

import club.getagrip.dday.auth.domain.RefreshTokenRow
import club.getagrip.dday.auth.domain.StoredUser
import club.getagrip.dday.common.time.StoredInstants
import club.getagrip.dday.common.time.utcInstant
import club.getagrip.dday.common.time.utcInstantOrNull
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.security.SecureRandom
import java.sql.ResultSet
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class RefreshSession(
    val token: RefreshTokenRow,
    val user: StoredUser,
)

@Repository
class RefreshTokenRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    private val random = SecureRandom()

    fun insert(
        userId: UUID,
        familyId: UUID,
        expiresAt: Instant,
        createdAt: Instant,
    ): String {
        val raw = newToken()
        jdbc
            .sql(
                """
                INSERT INTO refresh_token (
                    id, user_id, token_hash, family_id, expires_at, revoked_at, created_at
                )
                VALUES (
                    :id, :userId, :tokenHash, :familyId, :expiresAt, NULL, :createdAt
                )
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("userId", userId)
            .param("tokenHash", TokenHasher.sha256(raw))
            .param("familyId", familyId)
            .param("expiresAt", instants.bind(expiresAt))
            .param("createdAt", instants.bind(createdAt))
            .update()
        return raw
    }

    fun findSession(tokenHash: String): RefreshSession? =
        jdbc
            .sql(
                """
                SELECT
                    rt.user_id, rt.family_id, rt.expires_at, rt.revoked_at,
                    u.email, u.nickname, u.created_at AS user_created_at
                FROM refresh_token rt
                JOIN app_user u ON u.id = rt.user_id
                WHERE rt.token_hash = :tokenHash
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .query { rs, _ ->
                RefreshSession(
                    token = rs.toRow(),
                    user =
                        StoredUser(
                            id = rs.getObject("user_id", UUID::class.java),
                            email = rs.getString("email"),
                            nickname = rs.getString("nickname"),
                            createdAt = rs.utcInstant("user_created_at"),
                        ),
                )
            }.optional()
            .orElse(null)

    fun claimActive(
        tokenHash: String,
        now: Instant,
    ): Boolean =
        jdbc
            .sql(
                """
                UPDATE refresh_token
                SET revoked_at = :now
                WHERE token_hash = :tokenHash
                  AND revoked_at IS NULL
                  AND expires_at > :now
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .param("now", instants.bind(now))
            .update() == 1

    fun revokeFamily(
        familyId: UUID,
        now: Instant,
    ) {
        jdbc
            .sql(
                """
                UPDATE refresh_token
                SET revoked_at = :now
                WHERE family_id = :familyId
                  AND revoked_at IS NULL
                """.trimIndent(),
            ).param("familyId", familyId)
            .param("now", instants.bind(now))
            .update()
    }

    fun deleteByHash(tokenHash: String) {
        jdbc
            .sql("DELETE FROM refresh_token WHERE token_hash = :tokenHash")
            .param("tokenHash", tokenHash)
            .update()
    }

    private fun newToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun ResultSet.toRow(): RefreshTokenRow =
        RefreshTokenRow(
            userId = getObject("user_id", UUID::class.java),
            familyId = getObject("family_id", UUID::class.java),
            expiresAt = utcInstant("expires_at"),
            revokedAt = utcInstantOrNull("revoked_at"),
        )

    private companion object {
        const val TOKEN_BYTES = 32
    }
}
