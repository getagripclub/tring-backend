package club.getagrip.tring.database

import club.getagrip.dday.time.UtcTimestampMigration
import org.flywaydb.core.Flyway
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * Only the separately approved, pinned migrator image executes this entry point in
 * production. The root-owned host runner mounts reviewed SQL from the target tree
 * read-only; no target application JAR, callbacks or Flyway config is loaded.
 */
object ReviewedSqlMigration {
    private val migrationName = Regex("V([1-9][0-9]*)__[A-Za-z0-9_]+\\.sql")

    fun run(
        directory: String,
        from: String,
        to: String,
    ) {
        val start = requireNotNull(from.toIntOrNull()) { "Invalid reviewed migration start" }
        val end = requireNotNull(to.toIntOrNull()) { "Invalid reviewed migration target" }
        val location = validateDirectory(Path.of(directory), start, end)
        val url = required("TRING_DB_URL")
        val separator = if ("?" in url) "&" else "?"
        val flyway =
            Flyway
                .configure()
                .dataSource("$url${separator}logServerErrorDetail=false", "tring_migration", required("TRING_MIGRATION_DB_PASSWORD"))
                .schemas("public")
                .defaultSchema("public")
                .locations(location)
                .javaMigrations(UtcTimestampMigration())
                .target(end.toString())
                .validateMigrationNaming(true)
                .load()
        flyway.configuration.dataSource.connection
            .use { requireRole(it, "tring_migration") }
        applyReviewedSqlMigrations(flyway, start, end)
    }

    internal fun validateDirectory(
        directory: Path,
        from: Int,
        to: Int,
    ): String {
        check(from >= 14 && to > from) { "Invalid reviewed migration range" }
        val root = directory.toAbsolutePath().normalize()
        check(Files.isDirectory(root, NOFOLLOW_LINKS)) { "Reviewed SQL directory missing" }
        val versions =
            Files.list(root).use { files ->
                files
                    .map { path ->
                        check(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Unexpected reviewed migration file type" }
                        val name = path.fileName.toString()
                        if (name == "B8__baseline.sql") {
                            0
                        } else {
                            val match = checkNotNull(migrationName.matchEntire(name)) { "Unexpected reviewed migration filename" }
                            checkNotNull(match.groupValues[1].toIntOrNull()) { "Invalid migration version" }
                        }
                    }.toList()
            }
        val pending = versions.filter { it > from }.sorted()
        check(
            versions.size == versions.distinct().size && pending.size == to - from &&
                pending.withIndex().all { (index, version) -> version == from + index + 1 },
        ) {
            "Reviewed SQL versions do not match the complete pending range"
        }
        return "filesystem:" + root.toString().replace('\\', '/')
    }

    private fun required(name: String): String = requireNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) { "$name is required" }
}

/** No baseline, repair, clean, role provisioning or global grant refresh on this path. */
internal fun applyReviewedSqlMigrations(
    flyway: Flyway,
    from: Int,
    to: Int,
) {
    val before = flyway.info()
    check(before.current()?.version?.version == from.toString()) { "Reviewed migration source version does not match database" }
    check(before.all().none { it.state.isFailed }) { "Failed Flyway history requires inspection" }
    val pending = before.pending().map { it.version?.version }
    check(pending.size == to - from && pending.withIndex().all { (index, version) -> version == (from + index + 1).toString() }) {
        "Database pending migrations do not match reviewed range"
    }
    flyway.migrate()
    flyway.validate()
    val after = flyway.info()
    check(after.current()?.version?.version == to.toString() && after.pending().isEmpty() && after.all().none { it.state.isFailed }) {
        "Reviewed SQL migration result did not match target"
    }
}
