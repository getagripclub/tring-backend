package tring.testsupport

import club.getagrip.tring.crypto.DdayTagNameIndex
import club.getagrip.tring.database.verifyTagNameIndexKey
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.test.context.support.TestPropertySourceUtils
import java.sql.DriverManager
import java.util.UUID
import javax.sql.DataSource

internal object TestPostgres {
    val url: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_URL")) { "Run ./scripts/test-postgres.sh or set TRING_TEST_DB_URL" }

    val user: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_USER"))

    val password: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_PASSWORD"))

    // The policy and function migrations target the production role name. The disposable
    // test server is initialized by a separate administrator, as production is.
    @Synchronized
    fun prepareRuntimeRole() {
        DriverManager.getConnection(url, user, password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    DO $$
                    BEGIN
                        IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'tring_app') THEN
                            CREATE ROLE tring_app NOLOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT;
                        END IF;
                    END $$;
                    """.trimIndent(),
                )
                statement
                    .executeQuery(
                        """
                        SELECT NOT (rolsuper OR rolbypassrls OR rolcreatedb OR rolcreaterole OR rolreplication OR rolinherit)
                            AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member = pg_roles.oid)
                        FROM pg_roles WHERE rolname='tring_app'
                        """.trimIndent(),
                    ).use { rows -> check(rows.next() && rows.getBoolean(1)) { "Unexpected disposable runtime role" } }
            }
        }
    }

    fun schema(): String = "test_" + UUID.randomUUID().toString().replace("-", "")
}

class PostgresTestInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(context: ConfigurableApplicationContext) {
        // This fixture owns its disposable schema. Production uses a validate-only strategy.
        TestPostgres.prepareRuntimeRole()
        val migration = RootBeanDefinition(FlywayMigrationStrategy::class.java)
        migration.setInstanceSupplier {
            FlywayMigrationStrategy {
                it.migrate()
                verifyTagNameIndexKey(
                    context.getBean(DataSource::class.java),
                    context.getBean(DdayTagNameIndex::class.java).keyMarker(),
                )
            }
        }
        migration.isPrimary = true
        (context as GenericApplicationContext).registerBeanDefinition("testSchemaMigration", migration)
        val schema = TestPostgres.schema()
        val separator = if ("?" in TestPostgres.url) "&" else "?"
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
            context,
            "spring.datasource.url=${TestPostgres.url}${separator}currentSchema=$schema",
            "spring.datasource.username=${TestPostgres.user}",
            "spring.datasource.password=${TestPostgres.password}",
            "spring.flyway.schemas=$schema",
            "spring.flyway.default-schema=$schema",
        )
    }
}
