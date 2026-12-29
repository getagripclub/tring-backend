package club.getagrip.tring.auth

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.UUID
import javax.sql.DataSource

@Component
class TransactionUserScope(
    private val dataSource: DataSource,
) {
    private val jdbc = JdbcClient.create(dataSource)

    // Call only with a UUID from an already-verified authentication context.
    internal fun bind(userId: UUID): UUID {
        // Reject autocommit or a transaction on another DataSource: SET LOCAL must live
        // on the same Spring-bound JDBC connection used by the repository.
        check(TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.hasResource(dataSource)) {
            "Authenticated user scope requires an active JDBC transaction"
        }
        val bound =
            jdbc
                .sql(
                    """
                    SELECT set_config('app.user_id', :userId, true)
                    WHERE COALESCE(NULLIF(current_setting('app.user_id', true), ''), :userId) = :userId
                    """.trimIndent(),
                ).param("userId", userId.toString())
                .query(String::class.java)
                .optional()
                .orElse(null)
        // REQUIRED can join an existing scope, but must never change its owner mid-transaction.
        if (bound != userId.toString()) {
            throw AuthenticationRequiredException()
        }
        return userId
    }
}
