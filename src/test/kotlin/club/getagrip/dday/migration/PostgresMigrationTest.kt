package club.getagrip.dday.migration

import club.getagrip.dday.time.UtcTimestampMigration
import dday.testsupport.TestPostgres
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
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
