package club.getagrip.tring.database

import java.security.MessageDigest
import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource

/** The runtime role can register the first marker, never replace or remove it. */
internal fun verifyTagNameIndexKey(
    dataSource: DataSource,
    marker: ByteArray,
) {
    dataSource.connection.use { connection ->
        connection.transactionIsolation = Connection.TRANSACTION_READ_COMMITTED
        connection.autoCommit = false
        try {
            connection
                .prepareStatement(
                    "INSERT INTO dday_tag_index_key (singleton, key_marker) VALUES (TRUE, ?) ON CONFLICT (singleton) DO NOTHING",
                ).use {
                    it.setBytes(1, marker)
                    it.executeUpdate()
                }
            connection.prepareStatement("SELECT key_marker FROM dday_tag_index_key WHERE singleton").use { statement ->
                statement.executeQuery().use { rows ->
                    check(rows.next() && MessageDigest.isEqual(marker, rows.getBytes(1))) {
                        "TRING_TAG_NAME_INDEX_KEY does not match the persisted tag-name index key"
                    }
                }
            }
            connection.commit()
        } catch (ex: SQLException) {
            connection.rollback()
            throw IllegalStateException("Tag-name index key verification failed (SQLSTATE ${ex.sqlState})")
        } catch (ex: Exception) {
            connection.rollback()
            throw ex
        }
    }
}
