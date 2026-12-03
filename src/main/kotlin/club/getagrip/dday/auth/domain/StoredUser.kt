package club.getagrip.dday.auth.domain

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
)
