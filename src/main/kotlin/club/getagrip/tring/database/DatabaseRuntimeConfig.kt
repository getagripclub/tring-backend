package club.getagrip.tring.database

import club.getagrip.tring.crypto.DdayTagNameIndex
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import javax.sql.DataSource

@Configuration
class DatabaseRuntimeConfig {
    @Bean
    fun validateDatabase(
        dataSource: DataSource,
        nameIndex: DdayTagNameIndex,
    ): FlywayMigrationStrategy =
        FlywayMigrationStrategy { flyway ->
            dataSource.connection.use { connection ->
                requireRole(connection, "tring_app")
                connection.createStatement().use { statement ->
                    statement
                        .executeQuery(
                            """
                            SELECT NOT has_schema_privilege(current_user, 'public', 'CREATE')
                                AND NOT has_database_privilege(current_user, current_database(), 'CREATE,TEMP')
                                AND NOT EXISTS (
                                    SELECT FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                                    WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f')
                                    AND (c.relowner = (SELECT oid FROM pg_roles WHERE rolname = current_user)
                                        OR (c.relkind IN ('r', 'p') AND has_table_privilege(current_user, c.oid, 'TRUNCATE,TRIGGER,REFERENCES')))
                                )
                                AND NOT has_table_privilege(current_user, 'public.flyway_schema_history', 'INSERT,UPDATE,DELETE,TRUNCATE')
                            """.trimIndent(),
                        ).use { rows ->
                            check(rows.next() && rows.getBoolean(1)) { "Application database role has schema management privileges" }
                        }
                }
            }
            // Never migrate from a long-running HTTP process.
            flyway.validate()
            check(flyway.info().pending().isEmpty()) { "Database migration must finish before starting the application" }
            verifyTagNameIndexKey(dataSource, nameIndex.keyMarker())
        }
}
