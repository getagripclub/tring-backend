package club.getagrip.tring.database

import club.getagrip.dday.time.UtcTimestampMigration
import club.getagrip.tring.crypto.DdayTagNameIndex
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.datasource.DriverManagerDataSource
import tring.testsupport.TestPostgres
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

class TagNameIndexKeyCheckTest {
    private val a = DdayTagNameIndex.fromKey("ab".repeat(32))
    private val b = DdayTagNameIndex.fromKey("ef".repeat(32))

    @Test
    fun `concurrent same key startups register once and restarts keep the marker`() =
        fixture { dataSource ->
            assertThat(concurrently(dataSource, a, a)).containsExactly(true, true)
            verifyTagNameIndexKey(dataSource, a.keyMarker())
            assertThatThrownBy { verifyTagNameIndexKey(dataSource, b.keyMarker()) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessage("TRING_TAG_NAME_INDEX_KEY does not match the persisted tag-name index key")
            verifyTagNameIndexKey(dataSource, a.keyMarker())
        }

    @Test
    fun `different keys racing first startup admit exactly one and marker cannot change`() =
        fixture { dataSource ->
            val results = concurrently(dataSource, a, b)
            assertThat(results).containsExactlyInAnyOrder(true, false)
            val accepted = if (results[0]) a else b
            val rejected = if (results[0]) b else a
            verifyTagNameIndexKey(dataSource, accepted.keyMarker())
            assertThatThrownBy { verifyTagNameIndexKey(dataSource, rejected.keyMarker()) }
                .isInstanceOf(IllegalStateException::class.java)
        }

    @Test
    fun `a tag cannot be written without a registered key marker even by the table owner`() =
        fixture { dataSource ->
            val owner = UUID.randomUUID()
            val id = UUID.randomUUID()
            dataSource.connection.use { connection ->
                connection.prepareStatement("INSERT INTO app_user(id,created_at) VALUES (?,now())").use {
                    it.setObject(1, owner)
                    it.executeUpdate()
                }
                connection
                    .prepareStatement(
                        "INSERT INTO dday_tag(id,user_id,name_ciphertext,name_hash,color) VALUES (?,?,?,?,'#112233')",
                    ).use {
                        it.setObject(1, id)
                        it.setObject(2, owner)
                        it.setString(3, "fixture")
                        it.setBytes(4, a.hash(owner, "fixture"))
                        assertThatThrownBy { it.executeUpdate() }.isInstanceOf(SQLException::class.java)
                        verifyTagNameIndexKey(dataSource, a.keyMarker())
                        assertThat(it.executeUpdate()).isEqualTo(1)
                    }
            }
        }

    private fun concurrently(
        dataSource: DataSource,
        first: DdayTagNameIndex,
        second: DdayTagNameIndex,
    ): List<Boolean> {
        val gate = CountDownLatch(1)
        val futures =
            listOf(first, second).map { index ->
                CompletableFuture.supplyAsync {
                    check(gate.await(10, TimeUnit.SECONDS))
                    try {
                        verifyTagNameIndexKey(dataSource, index.keyMarker())
                        true
                    } catch (ex: IllegalStateException) {
                        assertThat(ex.message).isEqualTo("TRING_TAG_NAME_INDEX_KEY does not match the persisted tag-name index key")
                        false
                    }
                }
            }
        gate.countDown()
        return futures.map { it.get(15, TimeUnit.SECONDS) }
    }

    private fun fixture(action: (DataSource) -> Unit) {
        TestPostgres.prepareRuntimeRole()
        val schema = TestPostgres.schema()
        try {
            Flyway
                .configure()
                .dataSource(TestPostgres.url, TestPostgres.user, TestPostgres.password)
                .schemas(schema)
                .defaultSchema(schema)
                .javaMigrations(UtcTimestampMigration())
                .load()
                .migrate()
            val separator = if ("?" in TestPostgres.url) "&" else "?"
            action(
                DriverManagerDataSource("${TestPostgres.url}${separator}currentSchema=$schema", TestPostgres.user, TestPostgres.password),
            )
        } finally {
            DriverManager.getConnection(TestPostgres.url, TestPostgres.user, TestPostgres.password).use { connection ->
                connection.createStatement().use { it.execute("DROP SCHEMA $schema CASCADE") }
            }
        }
    }
}
