package club.getagrip.tring.auth

import club.getagrip.tring.alert.DiscordErrorAlerts
import club.getagrip.tring.alert.ErrorAlertKind
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Instant
import java.util.UUID

/** Participates in the caller's OAuth/rotation/logout transaction. */
@Service
class LoginSessions(
    private val devices: DeviceRepository,
    private val accountDevices: AccountDeviceRepository,
    private val sessions: LoginSessionRepository,
    private val logs: LoginLogRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val alerts: DiscordErrorAlerts,
) {
    fun start(
        userId: UUID,
        device: DeviceRegistration?,
        provider: OAuthProvider,
        now: Instant,
    ): UUID {
        val deviceId =
            device?.let { registration ->
                devices.register(registration, now).also {
                    val newLink = accountDevices.link(userId, it, now)
                    if (newLink && accountDevices.hasAtLeast(userId, DEVICE_ALERT_THRESHOLD)) {
                        alertAfterCommit()
                    }
                }
            }
        val id = sessions.start(userId, deviceId, now)
        logs.record(userId, id, provider, now)
        return id
    }

    // A failed login must neither retain the registration nor notify administrators about it.
    private fun alertAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() {
                    alerts.notify(ErrorAlertKind.DEVICE_REGISTRATION_THRESHOLD)
                }
            },
        )
    }

    fun markTokenIssued(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ) {
        devices.markTokenIssued(userId, sessionId, now)
    }

    fun isActive(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ): Boolean = sessions.isActive(userId, sessionId, now)

    fun revoke(
        userId: UUID,
        sessionId: UUID,
        now: Instant,
    ) {
        sessions.revoke(userId, sessionId, now)
        refreshTokens.revokeFamily(sessionId, now)
    }

    private companion object {
        const val DEVICE_ALERT_THRESHOLD = 10
    }
}
