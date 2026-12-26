package club.getagrip.tring.time

import club.getagrip.dday.time.timestamptzMigration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class UtcTimestampMigrationTest {
    @Test
    fun `epoch millis move to utc timestamps without a seoul shift`() {
        DriverManager.getConnection("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "sa", "").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    CREATE TABLE app_user (
                        id UUID PRIMARY KEY,
                        created_at BIGINT NOT NULL
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    CREATE TABLE refresh_token (
                        id UUID PRIMARY KEY,
                        expires_at BIGINT NOT NULL,
                        revoked_at BIGINT,
                        created_at BIGINT NOT NULL
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    CREATE TABLE dday (
                        id UUID PRIMARY KEY,
                        target_date DATE NOT NULL,
                        created_at BIGINT NOT NULL,
                        updated_at BIGINT NOT NULL
                    )
                    """.trimIndent(),
                )
                statement.execute(
                    """
                    CREATE TABLE social_account (
                        id UUID PRIMARY KEY,
                        created_at BIGINT NOT NULL,
                        updated_at BIGINT NOT NULL
                    )
                    """.trimIndent(),
                )
                val instant = Instant.parse("2026-11-29T23:55:00.123Z")
                val later = instant.plusMillis(9)
                val user = UUID.fromString("00000000-0000-0000-0000-000000000001")
                val token = UUID.fromString("00000000-0000-0000-0000-000000000002")
                val dday = UUID.fromString("00000000-0000-0000-0000-000000000003")
                connection.prepareStatement("INSERT INTO app_user VALUES (?, ?)").use { insert ->
                    insert.setObject(1, user)
                    insert.setLong(2, instant.toEpochMilli())
                    insert.execute()
                }
                connection.prepareStatement("INSERT INTO refresh_token VALUES (?, ?, ?, ?)").use { insert ->
                    insert.setObject(1, token)
                    insert.setLong(2, later.toEpochMilli())
                    insert.setNull(3, Types.BIGINT)
                    insert.setLong(4, instant.toEpochMilli())
                    insert.execute()
                }
                connection.prepareStatement("INSERT INTO dday VALUES (?, ?, ?, ?)").use { insert ->
                    insert.setObject(1, dday)
                    insert.setObject(2, LocalDate.parse("2026-11-30"))
                    insert.setLong(3, instant.toEpochMilli())
                    insert.setLong(4, later.toEpochMilli())
                    insert.execute()
                }
                for (sql in timestamptzMigration("H2")) {
                    statement.execute(sql)
                }
                val createdAt =
                    connection
                        .prepareStatement("SELECT created_at FROM app_user WHERE id = ?")
                        .use { query ->
                            query.setObject(1, user)
                            query.executeQuery().use { rows ->
                                check(rows.next())
                                rows.getObject(1, OffsetDateTime::class.java)
                            }
                        }
                assertThat(createdAt.offset).isEqualTo(ZoneOffset.UTC)
                assertThat(createdAt.toInstant()).isEqualTo(instant)
                assertThat(createdAt.toInstant()).isNotEqualTo(instant.minusSeconds(9 * 3600))
                connection.prepareStatement("SELECT expires_at, revoked_at, created_at FROM refresh_token").use { query ->
                    query.executeQuery().use { rows ->
                        check(rows.next())
                        assertThat(rows.getObject(1, OffsetDateTime::class.java).toInstant()).isEqualTo(later)
                        assertThat(rows.getObject(2, OffsetDateTime::class.java)).isNull()
                        assertThat(rows.getObject(3, OffsetDateTime::class.java).toInstant()).isEqualTo(instant)
                    }
                }
                connection.prepareStatement("SELECT target_date, updated_at FROM dday").use { query ->
                    query.executeQuery().use { rows ->
                        check(rows.next())
                        assertThat(rows.getObject(1, LocalDate::class.java)).isEqualTo(LocalDate.parse("2026-11-30"))
                        assertThat(rows.getObject(2, OffsetDateTime::class.java).toInstant()).isEqualTo(later)
                    }
                }
                connection.prepareStatement("SELECT COUNT(*) FROM social_account").use { query ->
                    query.executeQuery().use { rows ->
                        check(rows.next())
                        assertThat(rows.getLong(1)).isZero()
                    }
                }
            }
        }
    }

    @Test
    fun `postgres uses an exact millisecond interval and other products are rejected`() {
        val postgres = timestamptzMigration("PostgreSQL").joinToString("\n")
        assertThat(postgres).contains("CAST(created_at AS NUMERIC) * INTERVAL '1 millisecond'")
        assertThat(postgres).doesNotContain("DATEADD")
        assertThat(timestamptzMigration("H2").joinToString("\n")).contains("DATEADD('MILLISECOND'")
        assertThatThrownBy { timestamptzMigration("MySQL") }
            .isInstanceOf(org.flywaydb.core.api.FlywayException::class.java)
            .hasMessageContaining("MySQL")
    }
}
