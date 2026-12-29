package club.getagrip.tring.migration

import club.getagrip.dday.time.UtcTimestampMigration
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import tring.testsupport.TestPostgres
import java.sql.DriverManager

class PostgresMigrationTest {
    @Test
    fun `baseline and historical upgrade produce equivalent PostgreSQL schemas`() {
        val baseVersion = System.getenv("TRING_TEST_BASE_MIGRATION") ?: "6"
        val freshSchema = TestPostgres.schema()
        val upgradeSchema = TestPostgres.schema()
        val fresh = flyway(freshSchema)
        fresh.migrate()
        fresh.validate()

        val historical = flyway(upgradeSchema, baseVersion, historical = true)
        historical.migrate()
        val originalHistory = history(upgradeSchema)
        assertThat(originalHistory.first()).startsWith("1|")
        assertThat(
            fresh
                .info()
                .applied()
                .first { it.version != null }
                .version.version,
        ).isEqualTo("8")
        assertThat(
            fresh
                .info()
                .applied()
                .first { it.version != null }
                .script,
        ).isEqualTo("B8__baseline.sql")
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
        assertThat(history(upgradeSchema).take(originalHistory.size)).isEqualTo(originalHistory)
        assertThat(
            upgraded
                .info()
                .applied()
                .last()
                .version,
        ).isEqualTo(
            fresh
                .info()
                .applied()
                .last()
                .version,
        )
        assertThat(schemaSnapshot(upgradeSchema)).isEqualTo(schemaSnapshot(freshSchema))
        assertThat(history(upgradeSchema).none { it.contains("B8__baseline.sql") }).isTrue()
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
        flyway(schema, "7", historical = true).migrate()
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

    @Test
    fun `V16 makes existing V15 schedules visible without changing recurrence or timestamp`() {
        val schema = TestPostgres.schema()
        flyway(schema, "15").migrate()
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = schema
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    """
                    INSERT INTO app_user (id, email, nickname, created_at)
                    VALUES ('00000000-0000-0000-0000-000000000001', null, null, TIMESTAMPTZ '2026-01-01 00:00:00+00')
                    """.trimIndent(),
                )
                statement.executeUpdate(
                    """
                    INSERT INTO dday (id, user_id, name, target_date, created_at, updated_at, repeat_frequency, repeat_day)
                    VALUES ('00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000001',
                    'Migration fixture', DATE '2028-02-01', TIMESTAMPTZ '2026-01-01 00:00:00+00',
                    TIMESTAMPTZ '2026-01-02 00:00:00+00', 'MONTHLY', 1)
                    """.trimIndent(),
                )
            }
        }
        val before = history(schema)
        flyway(schema).apply {
            migrate()
            validate()
        }
        assertThat(history(schema).take(before.size)).isEqualTo(before)
        assertThat(query(schema, "SELECT concat_ws('|', hidden, repeat_frequency, repeat_day, updated_at AT TIME ZONE 'UTC') FROM dday"))
            .containsExactly("f|MONTHLY|1|2026-01-02 00:00:00")
    }

    private fun history(schema: String): List<String> =
        query(
            schema,
            """
            SELECT concat_ws('|', version, type, script, checksum, success)
            FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank
            """.trimIndent(),
        )

    private fun schemaSnapshot(schema: String): List<String> =
        query(
            schema,
            """
            SELECT concat_ws('|', 'column', table_name, column_name, data_type,
                character_maximum_length, datetime_precision, is_nullable, column_default)
            FROM information_schema.columns
            WHERE table_schema = current_schema() AND table_name <> 'flyway_schema_history'
            UNION ALL
            SELECT concat_ws('|', 'enum', t.typname, e.enumsortorder, e.enumlabel)
            FROM pg_type t JOIN pg_enum e ON e.enumtypid = t.oid
            JOIN pg_namespace n ON n.oid = t.typnamespace
            WHERE n.nspname = current_schema()
            UNION ALL
            SELECT concat_ws('|', 'constraint', c.relname, con.conname, pg_get_constraintdef(con.oid))
            FROM pg_constraint con JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE n.nspname = current_schema() AND c.relname <> 'flyway_schema_history'
            UNION ALL
            SELECT concat_ws('|', 'policy', tablename, policyname, roles, cmd, qual, with_check)
            FROM pg_policies WHERE schemaname = current_schema()
            UNION ALL
            SELECT concat_ws('|', 'rls', relname, relrowsecurity, relforcerowsecurity)
            FROM pg_class WHERE relnamespace = current_schema()::regnamespace AND relname IN ('dday','app_user')
            UNION ALL
            SELECT concat_ws('|', 'index', tablename, indexname, indexdef)
            FROM pg_indexes WHERE schemaname = current_schema() AND tablename <> 'flyway_schema_history'
            ORDER BY 1
            """.trimIndent(),
        ).map { it.replace("$schema.", "schema.").replace("\"$schema\".", "\"schema\".") }

    private fun query(
        schema: String,
        sql: String,
    ): List<String> =
        DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
            connection.schema = schema
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rows ->
                    buildList { while (rows.next()) add(rows.getString(1)) }
                }
            }
        }

    private fun flyway(
        schema: String,
        target: String? = null,
        historical: Boolean = false,
    ): Flyway {
        TestPostgres.prepareRuntimeRole()
        return Flyway
            .configure()
            .dataSource(TestPostgres.url, TestPostgres.user, TestPostgres.password)
            .schemas(schema)
            .defaultSchema(schema)
            .javaMigrations(UtcTimestampMigration())
            .apply {
                if (target != null) target(target)
                if (historical) configuration(mapOf("flyway.baselineMigrationPrefix" to "HistoricalBaseline"))
            }.load()
    }
}
