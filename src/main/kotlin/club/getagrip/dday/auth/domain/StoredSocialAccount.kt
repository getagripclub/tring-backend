package club.getagrip.dday.auth.domain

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
)
