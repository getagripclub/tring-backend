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
        for (historical in listOf(false, true)) {
            val schema = TestPostgres.schema()
            try {
                val location = ReviewedSqlMigration.validateDirectory(sql, 14, 17)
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
            } finally {
                DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                    connection.createStatement().use { it.execute("DROP SCHEMA $schema CASCADE") }
                }
            }
        }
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
