package club.getagrip.tring.database

import club.getagrip.dday.time.UtcTimestampMigration
import org.flywaydb.core.Flyway
import java.sql.Connection

/**
 * Separate, short-lived deployment entry point. No HTTP server, JWT key, or application
 * encryption key is needed. The normal application never loads migration credentials.
 */
object DatabaseMigration {
    fun run() {
        val flyway =
            Flyway
                .configure()
                .dataSource(required("TRING_DB_URL"), "tring_migration", required("TRING_MIGRATION_DB_PASSWORD"))
                .schemas("public")
                .defaultSchema("public")
                .javaMigrations(UtcTimestampMigration())
                .load()
        flyway.configuration.dataSource.connection.use { connection ->
            requireRole(connection, "tring_migration")
        }
        flyway.migrate()
        flyway.configuration.dataSource.connection.use { connection ->
            connection.autoCommit = false
            connection.createStatement().use { statement ->
                // Explicit list: new tables must have their required grants reviewed.
                statement.execute("REVOKE ALL ON ALL TABLES IN SCHEMA public FROM PUBLIC, tring_app")
                statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.dday, public.holiday, public.refresh_token TO tring_app")
                statement.execute(
                    "REVOKE ALL (id, user_id, name_ciphertext, name_hash, color, index_key) ON public.dday_tag FROM PUBLIC, tring_app",
                )
                statement.execute("REVOKE ALL (user_id, dday_id, tag_id) ON public.dday_tag_assignment FROM PUBLIC, tring_app")
                statement.execute("GRANT SELECT, INSERT, DELETE ON public.dday_tag, public.dday_tag_assignment TO tring_app")
                statement.execute("GRANT UPDATE (name_ciphertext, name_hash, color) ON public.dday_tag TO tring_app")
                statement.execute("REVOKE ALL (singleton, key_marker) ON public.dday_tag_index_key FROM PUBLIC, tring_app")
                statement.execute("GRANT SELECT, INSERT ON public.dday_tag_index_key TO tring_app")
                statement.execute(
                    "GRANT SELECT, INSERT, UPDATE ON public.social_account, public.device, public.account_device, public.login_session TO tring_app",
                )
                statement.execute("REVOKE ALL (id, email, nickname, created_at) ON public.app_user FROM PUBLIC, tring_app")
                statement.execute("GRANT SELECT, INSERT, DELETE ON public.app_user TO tring_app")
                statement.execute("GRANT UPDATE (email, nickname) ON public.app_user TO tring_app")
                statement.execute("GRANT SELECT, INSERT ON public.login_log TO tring_app")
                statement.execute("GRANT USAGE ON TYPE public.device_platform TO tring_app")
                statement.execute("GRANT SELECT ON public.device_push_session TO tring_app")
                statement.execute("GRANT SELECT, DELETE ON public.device_push_subscription TO tring_app")
                statement.execute(
                    "REVOKE ALL (user_id, dday_id, device_id, occurrence_date, state, attempts, claim_id, next_attempt_at) ON public.dday_push_delivery FROM PUBLIC, tring_app",
                )
                statement.execute("GRANT SELECT, INSERT ON public.dday_push_delivery TO tring_app")
                statement.execute("GRANT UPDATE (state, attempts, claim_id, next_attempt_at) ON public.dday_push_delivery TO tring_app")
                statement.execute(
                    "REVOKE ALL (user_id, dday_id, occurrence_date, scheduled_at, next_check_at, recalculate_from) ON public.dday_push_job FROM PUBLIC, tring_app",
                )
                statement.execute("GRANT SELECT, INSERT, DELETE ON public.dday_push_job TO tring_app")
                statement.execute(
                    "GRANT UPDATE (occurrence_date, scheduled_at, next_check_at, recalculate_from) ON public.dday_push_job TO tring_app",
                )
                statement.execute("GRANT SELECT ON public.flyway_schema_history TO tring_app")
                statement.execute("GRANT SELECT, INSERT ON public.admin_alert TO tring_app")
                statement.execute("GRANT UPDATE (delivery_status, finished_at) ON public.admin_alert TO tring_app")
            }
            connection.commit()
        }
        flyway.validate()
    }

    private fun required(name: String): String = requireNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name is required" }
}

internal fun requireRole(
    connection: Connection,
    expected: String,
) {
    connection
        .prepareStatement(
            """
            SELECT session_user = ? AND current_user = ?
                AND NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit)
                AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member = pg_roles.oid)
                AND NOT EXISTS (SELECT FROM pg_database WHERE datname = current_database() AND datdba = pg_roles.oid)
            FROM pg_roles WHERE rolname = current_user
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, expected)
            statement.setString(2, expected)
            statement.executeQuery().use { rows ->
                check(rows.next() && rows.getBoolean(1)) { "Database role is not the separately provisioned $expected role" }
            }
        }
}
