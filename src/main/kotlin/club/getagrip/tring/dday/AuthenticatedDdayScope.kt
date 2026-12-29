package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.auth.TransactionUserScope
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class AuthenticatedDdayScope(
    private val authService: AuthService,
    private val transactionScope: TransactionUserScope,
) {
    fun bind(): UUID = transactionScope.bind(authService.currentUserId())
}
