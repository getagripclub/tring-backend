package club.getagrip.dday.dday.domain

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
    val date: LocalDate,
    val createdAt: Instant,
    val updatedAt: Instant,
)
