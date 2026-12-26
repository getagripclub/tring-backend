package tring.testsupport

import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.support.GenericApplicationContext
import org.springframework.test.context.support.TestPropertySourceUtils
import java.util.UUID

internal object TestPostgres {
    val url: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_URL")) { "Run ./scripts/test-postgres.sh or set TRING_TEST_DB_URL" }

    val user: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_USER"))

    val password: String
        get() = requireNotNull(System.getenv("TRING_TEST_DB_PASSWORD"))

    fun schema(): String = "test_" + UUID.randomUUID().toString().replace("-", "")
}

class PostgresTestInitializer : ApplicationContextInitializer<ConfigurableApplicationContext> {
    override fun initialize(context: ConfigurableApplicationContext) {
        // This fixture owns its disposable schema. Production uses a validate-only strategy.
        val migration = RootBeanDefinition(FlywayMigrationStrategy::class.java)
        migration.setInstanceSupplier { FlywayMigrationStrategy { it.migrate() } }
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
