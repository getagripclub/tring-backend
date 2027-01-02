package club.getagrip.tring.database

import club.getagrip.dday.time.UtcTimestampMigration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tring.testsupport.TestPostgres
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager

class ReviewedSqlMigrationTest {
    private val sql = Path.of("src/main/resources/db/migration")

    @TempDir
    lateinit var temporary: Path

    @Test
    fun `reviewed SQL directory rejects callbacks and unbounded extra migrations`() {
        Files.writeString(temporary.resolve("V15__fixture.sql"), "SELECT 1;")
        assertThat(ReviewedSqlMigration.validateDirectory(temporary, 14, 15)).startsWith("filesystem:")
        Files.writeString(temporary.resolve("beforeMigrate.sql"), "SELECT 1;")
        assertThatThrownBy { ReviewedSqlMigration.validateDirectory(temporary, 14, 15) }.isInstanceOf(IllegalStateException::class.java)
        Files.delete(temporary.resolve("beforeMigrate.sql"))
        Files.writeString(temporary.resolve("V16__extra.sql"), "SELECT 1;")
        assertThatThrownBy { ReviewedSqlMigration.validateDirectory(temporary, 14, 15) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `the filesystem-only runner validates both B8 and historical V6 upgrade histories`() {
        TestPostgres.prepareRuntimeRole()
        val previous = migrationFixture(17)
        val current = migrationFixture(18)
        val next = migrationFixture(19)
        for (historical in listOf(false, true)) {
            val schema = TestPostgres.schema()
            try {
                val location = ReviewedSqlMigration.validateDirectory(previous, 14, 17)
                val before = flyway(schema, location, 14, historical)
                before.migrate()
                val original = history(schema)
                if (historical) {
                    assertThat(original).anyMatch { it.startsWith("6|") }
                    assertThat(original).noneMatch { it.contains("B8__baseline.sql") }
                } else {
                    assertThat(original.first()).contains("B8__baseline.sql")
                }
                val reviewed = flyway(schema, location, 17, false)
                assertThatThrownBy { applyReviewedSqlMigrations(reviewed, 15, 17) }
                    .isInstanceOf(IllegalStateException::class.java)
                assertThat(history(schema)).isEqualTo(original)
                applyReviewedSqlMigrations(reviewed, 14, 17)
                assertThat(history(schema).take(original.size)).isEqualTo(original)
                assertThat(history(schema).last()).startsWith("17|")
                assertThat(reviewed.info().pending()).isEmpty()
                val v17History = history(schema)
                DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                    connection.schema = schema
                    connection.createStatement().use {
                        it.execute("INSERT INTO app_user(id,created_at) VALUES ('00000000-0000-0000-0000-000000000001',now())")
                        it.execute(
                            """
                            INSERT INTO dday(id,user_id,name,target_date,created_at,updated_at)
                            VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001',
                                    'legacy fixture',DATE '2027-01-02',now(),now())
                            """.trimIndent(),
                        )
                    }
                }
                val latest = flyway(schema, ReviewedSqlMigration.validateDirectory(current, 17, 18), 18, false)
                applyReviewedSqlMigrations(latest, 17, 18)
                assertThat(history(schema).take(v17History.size)).isEqualTo(v17History)
                assertThat(history(schema).last()).startsWith("18|")
                DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                    connection.schema = schema
                    connection.createStatement().use { statement ->
                        statement.executeQuery("SELECT notification_enabled, target_time FROM dday").use { rows ->
                            assertThat(rows.next()).isTrue()
                            assertThat(rows.getBoolean(1)).isFalse()
                            assertThat(rows.getObject(2)).isNull()
                        }
                        statement.executeQuery("SELECT count(*) FROM dday_push_job").use { rows ->
                            assertThat(rows.next()).isTrue()
                            assertThat(rows.getLong(1)).isZero()
                        }
                    }
                }
                val v18History = history(schema)
                val upgraded = flyway(schema, ReviewedSqlMigration.validateDirectory(next, 18, 19), 19, false)
                applyReviewedSqlMigrations(upgraded, 18, 19)
                assertThat(history(schema).take(v18History.size)).isEqualTo(v18History)
                assertThat(history(schema).last()).startsWith("19|")
                DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                    connection.schema = schema
                    connection.createStatement().use { statement ->
                        // Old V18-compatible writes still work and produce a reservation.
                        statement.executeUpdate("UPDATE dday SET notification_enabled=true, target_date=DATE '2099-12-31'")
                        statement.executeQuery("SELECT next_check_at FROM push_next_job_time()").use { rows ->
                            assertThat(rows.next()).isTrue()
                        }
                        statement.executeQuery("SELECT count(*) FROM push_due_jobs()").use { rows ->
                            assertThat(rows.next()).isTrue()
                        }
                    }
                }
            } finally {
                DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                    connection.createStatement().use { it.execute("DROP SCHEMA IF EXISTS $schema CASCADE") }
                }
            }
        }
    }

    private fun migrationFixture(target: Int): Path {
        val directory = Files.createDirectory(temporary.resolve("v$target"))
        Files.list(sql).use { files ->
            files
                .filter { path ->
                    val name = path.fileName.toString()
                    name == "B8__baseline.sql" || (
                        name
                            .substringBefore("__")
                            .removePrefix("V")
                            .toIntOrNull()
                            ?.let { it <= target } == true
                    )
                }.forEach { Files.copy(it, directory.resolve(it.fileName)) }
        }
        return directory
    }

    private fun history(schema: String): List<String> =
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = schema
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT concat_ws('|',version,script,checksum) FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",
                    ).use { rows ->
                        buildList { while (rows.next()) add(rows.getString(1)) }
                    }
            }
        }

    private fun flyway(
        schema: String,
        location: String,
        target: Int,
        historical: Boolean,
    ): Flyway =
        Flyway
            .configure()
            .dataSource(TestPostgres.url, TestPostgres.user, TestPostgres.password)
            .schemas(schema)
            .defaultSchema(schema)
            .locations(location)
            .javaMigrations(UtcTimestampMigration())
            .target(target.toString())
            .apply { if (historical) configuration(mapOf("flyway.baselineMigrationPrefix" to "HistoricalBaseline")) }
            .load()
}
