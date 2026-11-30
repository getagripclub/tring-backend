package club.getagrip.dday.time

import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.flywaydb.core.api.migration.Context
import org.flywaydb.core.api.migration.JavaMigration

/**
 * Converts BIGINT epoch milliseconds to TIMESTAMP WITH TIME ZONE.
 *
 * Those columns were written with Instant.toEpochMilli() from Clock.systemUTC().
 * An epoch millisecond is an absolute instant, so the value is copied unchanged.
 * It is not shifted by nine hours. Holiday rows and D-Day target dates are calendar
 * dates and are left as they are. There is no Hibernate session to retcon: the JVM
 * default zone was never applied to these numbers.
 */
class UtcTimestampMigration : JavaMigration {
    override fun getVersion(): MigrationVersion = MigrationVersion.fromVersion("6")

    override fun getDescription(): String = "utc timestamps"

    override fun getChecksum(): Int {
        val h2 = timestamptzMigration("H2")
        val postgres = timestamptzMigration("PostgreSQL")
        return h2.hashCode() * 31 + postgres.hashCode()
    }

    override fun canExecuteInTransaction(): Boolean = true

    override fun migrate(context: Context) {
        val product = context.connection.metaData.databaseProductName
        context.connection.createStatement().use { statement ->
            for (sql in timestamptzMigration(product)) {
                statement.execute(sql)
            }
        }
    }
}

internal fun timestamptzMigration(product: String): List<String> {
    val convert =
        when {
            product.contains("H2", ignoreCase = true) -> ::h2Epoch
            product.contains("PostgreSQL", ignoreCase = true) -> ::postgresEpoch
            else -> throw FlywayException("Cannot convert epoch-milli timestamps on $product")
        }
    return shift("app_user", listOf("created_at"), emptySet(), convert) +
        shift("refresh_token", listOf("expires_at", "revoked_at", "created_at"), setOf("revoked_at"), convert) +
        shift("dday", listOf("created_at", "updated_at"), emptySet(), convert) +
        shift("social_account", listOf("created_at", "updated_at"), emptySet(), convert)
}

private fun shift(
    table: String,
    columns: List<String>,
    nullable: Set<String>,
    convert: (String) -> String,
): List<String> {
    val add =
        columns.map { column ->
            "ALTER TABLE $table ADD COLUMN ${column}_utc TIMESTAMP WITH TIME ZONE"
        }
    val assignments = columns.joinToString(", ") { column -> "${column}_utc = ${convert(column)}" }
    val drop = columns.map { column -> "ALTER TABLE $table DROP COLUMN $column" }
    val rename = columns.map { column -> "ALTER TABLE $table RENAME COLUMN ${column}_utc TO $column" }
    val required =
        columns.filterNot { it in nullable }.map { column ->
            "ALTER TABLE $table ALTER COLUMN $column SET NOT NULL"
        }
    return add + "UPDATE $table SET $assignments" + drop + rename + required
}

private fun h2Epoch(column: String): String = "DATEADD('MILLISECOND', $column, TIMESTAMP WITH TIME ZONE '1970-01-01 00:00:00+00')"

private fun postgresEpoch(column: String): String =
    "(TIMESTAMP WITH TIME ZONE '1970-01-01 00:00:00+00' + (CAST($column AS NUMERIC) * INTERVAL '1 millisecond'))"
