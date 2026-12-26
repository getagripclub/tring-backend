package club.getagrip.tring.migration

import club.getagrip.dday.time.UtcTimestampMigration
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import tring.testsupport.TestPostgres
import java.sql.DriverManager

class PostgresMigrationTest {
    @Test
    fun `fresh and previous schemas apply the same migrations on PostgreSQL`() {
        val baseVersion = System.getenv("TRING_TEST_BASE_MIGRATION") ?: "6"
        val freshSchema = TestPostgres.schema()
        val upgradeSchema = TestPostgres.schema()
        val fresh = flyway(freshSchema)
        fresh.migrate()
        fresh.validate()

        flyway(upgradeSchema, baseVersion).migrate()
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = upgradeSchema
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    INSERT INTO holiday (locdate, seq, date_name, is_holiday, date_kind, source)
                    VALUES (20260101, 1, 'Migration fixture', TRUE, '01', 'rest')
                    """.trimIndent(),
                )
            }
        }

        val upgraded = flyway(upgradeSchema)
        upgraded.migrate()
        upgraded.validate()
        assertThat(upgraded.info().applied().map { it.version?.version })
            .containsExactlyElementsOf(fresh.info().applied().map { it.version?.version })
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = upgradeSchema
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT date_name FROM holiday WHERE locdate = 20260101").use { rows ->
                    assertThat(rows.next()).isTrue()
                    assertThat(rows.getString(1)).isEqualTo("Migration fixture")
                }
            }
        }
    }

    @Test
    fun `V8 preserves real legacy D-Day rows from V7 and labels their format`() {
        val schema = TestPostgres.schema()
        flyway(schema, "7").migrate()
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = schema
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    INSERT INTO app_user (id,email,nickname,created_at)
                    VALUES ('00000000-0000-0000-0000-000000000001',null,null,TIMESTAMPTZ '2026-01-01 00:00:00+00')
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    INSERT INTO dday (id,user_id,name,target_date,created_at,updated_at)
                    VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001',
                    '기존 일정',DATE '2028-02-29',TIMESTAMPTZ '2026-01-01 00:00:00+00',TIMESTAMPTZ '2026-01-02 00:00:00+00')
                    """.trimIndent(),
                )
            }
        }
        flyway(schema).apply {
            migrate()
            validate()
        }
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = schema
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        """
                        SELECT name, name_format, target_date, created_at, updated_at FROM dday
                        """.trimIndent(),
                    ).use { rows ->
                        assertThat(rows.next()).isTrue()
                        assertThat(rows.getString("name")).isEqualTo("기존 일정")
                        assertThat(rows.getInt("name_format")).isZero()
                        assertThat(
                            rows.getObject("target_date", java.time.LocalDate::class.java),
                        ).isEqualTo(java.time.LocalDate.of(2028, 2, 29))
                        assertThat(
                            rows.getObject("created_at", java.time.OffsetDateTime::class.java).toInstant().toString(),
                        ).isEqualTo("2026-01-01T00:00:00Z")
                        assertThat(
                            rows.getObject("updated_at", java.time.OffsetDateTime::class.java).toInstant().toString(),
                        ).isEqualTo("2026-01-02T00:00:00Z")
                        assertThat(rows.next()).isFalse()
                    }
            }
        }
    }

    private fun flyway(
        schema: String,
        target: String? = null,
    ): Flyway =
        Flyway
            .configure()
            .dataSource(TestPostgres.url, TestPostgres.user, TestPostgres.password)
            .schemas(schema)
            .defaultSchema(schema)
            .javaMigrations(UtcTimestampMigration())
            .apply { if (target != null) target(target) }
            .load()
}
