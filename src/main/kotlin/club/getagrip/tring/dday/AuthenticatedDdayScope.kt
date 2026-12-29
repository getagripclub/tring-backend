package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.auth.AuthenticationRequiredException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.UUID
import javax.sql.DataSource

@Component
class AuthenticatedDdayScope(
    private val authService: AuthService,
    private val dataSource: DataSource,
) {
    private val jdbc = JdbcClient.create(dataSource)

    fun bind(): UUID {
        val userId = authService.currentUserId()
        // Reject autocommit or a transaction on another DataSource: SET LOCAL must live
        // on the same Spring-bound JDBC connection used by the repository.
        check(TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.hasResource(dataSource)) {
            "Authenticated D-Day scope requires an active JDBC transaction"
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
