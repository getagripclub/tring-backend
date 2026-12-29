package club.getagrip.tring.migration

import club.getagrip.dday.time.UtcTimestampMigration
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.crypto.DdayTagNameIndex
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Deliberately fixture-only. Never accepts a production URL, H2 path, or dump. */
@EnabledIfEnvironmentVariable(named = "TRING_REHEARSAL_CONTAINER", matches = "[0-9a-f]{64}")
class SyntheticDatabaseTransferTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `transfer H2 rows and restore the PostgreSQL backup`() {
        val container = System.getenv("TRING_REHEARSAL_CONTAINER")
        val labels =
            tools.jackson.databind.json.JsonMapper.builder().build().readTree(
                docker(container, "inspect", "--format", "{{json .Config.Labels}}", container),
            )
        assertThat(labels.path("club.getagrip.tring.purpose").asString()).isEqualTo("synthetic-db-rehearsal")
        val address = System.getenv("TRING_REHEARSAL_ADDRESS")
        require(address.matches(Regex("127\\.0\\.0\\.1:[0-9]+")))
        assertThat(docker(container, "port", container, "5432/tcp")).isEqualTo(address)
        val password = System.getenv("TRING_REHEARSAL_PASSWORD")
        val h2 = "jdbc:h2:file:${temp.resolve("source")}"
        val target = "jdbc:postgresql://$address/tring_rehearsal"
        val restored = "jdbc:postgresql://$address/tring_restored"
        val backupH2 = "jdbc:h2:file:${temp.resolve("source-rollback")}"
        flyway(h2, "sa", "", "5").migrate()
        DriverManager.getConnection(h2, "sa", "").use(::seedLegacyFixture)
        flyway(h2, "sa", "", "6").apply {
            migrate()
            validate()
        }
        // H2 is closed at this point. A file copy is unsafe while the DB is open.
        Files.copy(temp.resolve("source.mv.db"), temp.resolve("source-rollback.mv.db"))
        val baseline =
            Flyway
                .configure()
                .dataSource(target, "tring", password)
                .target("8")
                .javaMigrations(UtcTimestampMigration())
                .load()
        baseline.migrate()
        baseline.validate()
        assertThat(baseline.info().applied().mapNotNull { it.version?.version })
            .containsExactly("8")

        val expected =
            DriverManager.getConnection(h2, "sa", "").use { source ->
                val data = snapshot(source)
                assertThat(data.values.map { it.size }).containsExactly(2, 2, 2, 2, 2)
                assertThat(data.getValue("dday").flatten()).contains(LocalDate.parse("2026-11-30"), boundary)
                assertThat(data.getValue("refresh_token").map { it[5] }).contains(null, boundary.plusMillis(10))
                DriverManager.getConnection(target, "tring", password).use { copy(source, it) }
                data
            }
        DriverManager.getConnection(target, "tring", password).use { connection ->
            connection.createStatement().use {
                it.execute("CREATE ROLE tring_app NOLOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION NOINHERIT")
            }
        }
        val destination = flyway(target, "tring", password)
        destination.migrate()
        destination.validate()
        assertThat(
            destination.info().applied().mapNotNull {
                it.version?.version
            },
        ).containsExactly("8", "9", "10", "11", "12", "13", "14", "15", "16", "17")
        DriverManager.getConnection(target, "tring", password).use {
            assertThat(snapshot(it)).isEqualTo(expected)
            verifyConstraints(it)
        }
        // The physical copy proves the frozen source remains available for a pre-write rollback.
        DriverManager.getConnection("$backupH2;IFEXISTS=TRUE;ACCESS_MODE_DATA=r", "sa", "").use {
            assertThat(snapshot(it)).isEqualTo(expected)
        }

        // Simulate the new encrypted writer before backup: the secret is not part of the database.
        val keyring = "1:" + "ef".repeat(32)
        val owner = UUID.fromString(userA)
        val record = UUID.fromString(id(5))
        val crypto = DdayNameCrypto.fromKeyring(keyring)
        val ciphertext = crypto.encrypt(owner, record, "기념일")
        val tag = UUID.randomUUID()
        val tagCiphertext = crypto.encryptTagName(owner, tag, "개인 분류")
        val nameIndex = DdayTagNameIndex.fromKey("1234".repeat(16))
        val nameHash = nameIndex.hash(owner, "개인 분류")
        val encryptedSnapshot =
            DriverManager.getConnection(target, "tring", password).use { connection ->
                connection.prepareStatement("UPDATE dday SET name=?, name_format=1 WHERE id=?").use { statement ->
                    statement.setString(1, ciphertext)
                    statement.setObject(2, record)
                    assertThat(statement.executeUpdate()).isEqualTo(1)
                }
                connection.prepareStatement("INSERT INTO dday_tag_index_key (singleton,key_marker) VALUES (TRUE,?)").use {
                    it.setBytes(1, nameIndex.keyMarker())
                    assertThat(it.executeUpdate()).isEqualTo(1)
                }
                connection.prepareStatement("INSERT INTO dday_tag (id,user_id,name_ciphertext,name_hash,color) VALUES (?,?,?,?,?)").use {
                    it.setObject(1, tag)
                    it.setObject(2, owner)
                    it.setString(3, tagCiphertext)
                    it.setBytes(4, nameHash)
                    it.setString(5, "#ABCDEF")
                    assertThat(it.executeUpdate()).isEqualTo(1)
                }
                connection.prepareStatement("INSERT INTO dday_tag_assignment (user_id,dday_id,tag_id) VALUES (?,?,?)").use {
                    it.setObject(1, owner)
                    it.setObject(2, record)
                    it.setObject(3, tag)
                    assertThat(it.executeUpdate()).isEqualTo(1)
                }
                snapshot(connection)
            }

        docker(container, "exec", container, "pg_dump", "-U", "tring", "-Fc", "-f", "/tmp/rehearsal.dump", "tring_rehearsal")
        docker(container, "exec", container, "createdb", "-U", "tring", "tring_restored")
        docker(
            container,
            "exec",
            container,
            "pg_restore",
            "--exit-on-error",
            "-U",
            "tring",
            "-d",
            "tring_restored",
            "/tmp/rehearsal.dump",
        )
        flyway(restored, "tring", password).validate()
        DriverManager.getConnection(restored, "tring", password).use {
            assertThat(snapshot(it)).isEqualTo(encryptedSnapshot)
            it.prepareStatement("SELECT name,name_format FROM dday WHERE id=?").use { statement ->
                statement.setObject(1, record)
                statement.executeQuery().use { row ->
                    assertThat(row.next()).isTrue()
                    assertThat(row.getInt("name_format")).isEqualTo(1)
                    assertThat(row.getString("name")).isEqualTo(ciphertext)
                    assertThat(DdayNameCrypto.fromKeyring(keyring).decrypt(owner, record, row.getString("name"))).isEqualTo("기념일")
                }
            }
            it
                .prepareStatement(
                    """
                    SELECT t.name_ciphertext, t.name_hash, t.color, a.dday_id
                    FROM dday_tag t JOIN dday_tag_assignment a ON a.user_id=t.user_id AND a.tag_id=t.id
                    WHERE t.id=? AND t.user_id=?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, tag)
                    statement.setObject(2, owner)
                    statement.executeQuery().use { row ->
                        assertThat(row.next()).isTrue()
                        assertThat(row.getString("name_ciphertext")).isEqualTo(tagCiphertext)
                        assertThat(row.getBytes("name_hash")).isEqualTo(nameHash)
                        assertThat(crypto.decryptTagName(owner, tag, row.getString("name_ciphertext"))).isEqualTo("개인 분류")
                        assertThat(row.getString("color")).isEqualTo("#ABCDEF")
                        assertThat(row.getObject("dday_id", UUID::class.java)).isEqualTo(record)
                        assertThat(row.next()).isFalse()
                    }
                }
            it.createStatement().use { statement ->
                statement.executeQuery("SELECT key_marker FROM dday_tag_index_key WHERE singleton").use { row ->
                    assertThat(row.next()).isTrue()
                    assertThat(row.getBytes(1)).isEqualTo(nameIndex.keyMarker())
                }
            }
            verifyConstraints(it)
        }
    }

    private fun flyway(
        url: String,
        user: String,
        password: String,
        version: String? = null,
    ): Flyway =
        Flyway
            .configure()
            .dataSource(url, user, password)
            .javaMigrations(UtcTimestampMigration())
            .apply {
                if (version != null) {
                    target(version)
                    configuration(mapOf("flyway.baselineMigrationPrefix" to "HistoricalBaseline"))
                }
            }.load()

    private fun seedLegacyFixture(connection: Connection) {
        val ms = boundary.toEpochMilli()
        val rows =
            listOf(
                """
                INSERT INTO app_user (id,email,nickname,created_at) VALUES
                    ('$userA',NULL,'테스트 사용자',$ms),('$userB','fixture@example.invalid',NULL,${ms + 1})
                """,
                """
                INSERT INTO social_account (id,user_id,provider,provider_user_id,created_at,updated_at) VALUES
                    ('${id(3)}','$userA','google','synthetic-google',$ms,${ms + 1}),
                    ('${id(4)}','$userB','apple','synthetic-apple',${ms + 2},${ms + 3})
                """,
                """
                INSERT INTO dday (id,user_id,name,target_date,created_at,updated_at) VALUES
                    ('${id(5)}','$userA','기념일',DATE '2026-11-30',$ms,${ms + 5}),
                    ('${id(6)}','$userB','윤년',DATE '2028-02-29',${ms + 1},${ms + 6})
                """,
                """
                INSERT INTO refresh_token (id,user_id,token_hash,family_id,expires_at,revoked_at,created_at) VALUES
                    ('${id(7)}','$userA','fixture-token-a','${id(10)}',${ms + 86_400_000},NULL,$ms),
                    ('${id(8)}','$userA','fixture-token-b','${id(10)}',${ms + 86_400_000},${ms + 10},${ms + 1})
                """,
                """
                INSERT INTO holiday (locdate,seq,date_name,is_holiday,date_kind,source) VALUES
                    (20261225,1,'성탄절',TRUE,'01','rest'),
                    (20261225,2,'같은 날짜 별도 행사',FALSE,'02','anniversary')
                """,
            )
        connection.createStatement().use { statement -> rows.forEach { statement.executeUpdate(it.trimIndent()) } }
    }

    private fun copy(
        source: Connection,
        target: Connection,
    ) {
        target.autoCommit = false
        try {
            for ((table, columns) in tables) {
                val insert = "INSERT INTO $table (${columns.joinToString()}) VALUES (${columns.joinToString { "?" }})"
                source.createStatement().use { query ->
                    query.executeQuery("SELECT ${columns.joinToString()} FROM $table").use { rows ->
                        target.prepareStatement(insert).use { statement ->
                            while (rows.next()) {
                                columns.indices.forEach { statement.setObject(it + 1, rows.getObject(it + 1)) }
                                statement.addBatch()
                            }
                            statement.executeBatch()
                        }
                    }
                }
            }
            target.commit()
        } catch (error: Exception) {
            target.rollback()
            throw error
        }
    }

    private fun snapshot(connection: Connection): Map<String, List<List<Any?>>> =
        tables.mapValues { (table, columns) ->
            val order = if (table == "holiday") "locdate,date_name" else "id"
            connection.createStatement().use { query ->
                query.executeQuery("SELECT ${columns.joinToString()} FROM $table ORDER BY $order").use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(
                                columns.mapIndexed { index, column ->
                                    when {
                                        column.endsWith("_at") -> rows.getObject(index + 1, OffsetDateTime::class.java)?.toInstant()
                                        column == "target_date" -> rows.getObject(index + 1, LocalDate::class.java)
                                        else -> rows.getObject(index + 1)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

    private fun verifyConstraints(connection: Connection) {
        connection.createStatement().use { statement ->
            fun rejected(
                sql: String,
                state: String,
            ) {
                assertThat(catchThrowableOfType(SQLException::class.java) { statement.executeUpdate(sql) }?.sqlState).isEqualTo(state)
            }
            rejected("UPDATE dday SET user_id = '${id(99)}' WHERE id = '${id(5)}'", "23503")
            rejected("UPDATE social_account SET provider = 'invalid' WHERE id = '${id(3)}'", "23514")
            rejected("UPDATE refresh_token SET token_hash = 'fixture-token-a' WHERE id = '${id(8)}'", "23505")
            rejected("UPDATE social_account SET provider = 'google', provider_user_id = 'synthetic-google' WHERE id = '${id(4)}'", "23505")
            rejected("UPDATE holiday SET date_name = '성탄절' WHERE seq = 2", "23505")
        }
        connection.autoCommit = false
        try {
            connection.createStatement().use { it.executeUpdate("DELETE FROM app_user WHERE id = '$userA'") }
            val afterDelete = snapshot(connection)
            assertThat(afterDelete.getValue("dday").size).isEqualTo(1)
            assertThat(afterDelete.getValue("social_account").size).isEqualTo(1)
            assertThat(afterDelete.getValue("refresh_token")).isEmpty()
        } finally {
            connection.rollback()
            connection.autoCommit = true
        }
    }

    private fun docker(
        container: String,
        vararg command: String,
    ): String {
        require(container.matches(Regex("[0-9a-f]{64}")))
        val output = Files.createTempFile(temp, "docker-", ".txt").toFile()
        val process = ProcessBuilder("docker", *command).redirectErrorStream(true).redirectOutput(output).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("Docker command timed out: ${command.first()}")
        }
        check(process.exitValue() == 0) { "Docker command failed: ${command.first()}\n${output.readText()}" }
        return output.readText().trim()
    }

    private companion object {
        fun id(suffix: Int) = "00000000-0000-0000-0000-${suffix.toString().padStart(12, '0')}"

        val userA = id(1)
        val userB = id(2)
        val boundary = Instant.parse("2026-11-29T23:55:00.123Z")

        // Parent rows first; the PostgreSQL Flyway history always comes from its own migration.
        val tables =
            linkedMapOf(
                "app_user" to listOf("id", "email", "nickname", "created_at"),
                "social_account" to listOf("id", "user_id", "provider", "provider_user_id", "created_at", "updated_at"),
                "dday" to listOf("id", "user_id", "name", "target_date", "created_at", "updated_at"),
                "refresh_token" to listOf("id", "user_id", "token_hash", "family_id", "expires_at", "revoked_at", "created_at"),
                "holiday" to listOf("locdate", "seq", "date_name", "is_holiday", "date_kind", "source"),
            )
    }
}
