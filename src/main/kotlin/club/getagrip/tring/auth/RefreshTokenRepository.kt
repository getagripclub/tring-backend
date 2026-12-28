package club.getagrip.tring.auth

import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import club.getagrip.tring.time.utcInstantOrNull
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.security.SecureRandom
import java.sql.ResultSet
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class RefreshTokenRow(
    val userId: UUID,
    val familyId: UUID,
    val expiresAt: Instant,
    val revokedAt: Instant?,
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

    fun findUnexpiredByHash(
        tokenHash: String,
        now: Instant,
    ): RefreshTokenRow? =
        jdbc
            .sql(
                """
                SELECT user_id, family_id, expires_at, revoked_at
                FROM refresh_token
                WHERE token_hash = :tokenHash AND expires_at > :now
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .param("now", instants.bind(now))
            .query { rs, _ -> rs.toRow() }
            .optional()
            .orElse(null)

    fun hasActiveSession(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ): Boolean =
        jdbc
            .sql(
                """
                SELECT EXISTS (
                    SELECT 1 FROM refresh_token
                    WHERE user_id = :userId
                      AND family_id = :sessionId
                      AND revoked_at IS NULL
                      AND expires_at > :now
                )
                """.trimIndent(),
            ).param("userId", userId)
            .param("sessionId", sessionId)
            .param("now", instants.bind(now))
            .query(Boolean::class.java)
            .single()

    fun claimActive(
        tokenHash: String,
        now: Instant,
    ): RefreshTokenRow? =
        jdbc
            .sql(
                """
                UPDATE refresh_token
                SET revoked_at = :now
                WHERE token_hash = :tokenHash
                  AND revoked_at IS NULL
                  AND expires_at > :now
                RETURNING user_id, family_id, expires_at, revoked_at
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .param("now", instants.bind(now))
            .query { rs, _ -> rs.toRow() }
            .optional()
            .orElse(null)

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
