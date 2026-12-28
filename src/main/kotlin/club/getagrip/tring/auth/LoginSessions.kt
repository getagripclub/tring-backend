package club.getagrip.tring.auth

import org.springframework.stereotype.Service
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
) {
    fun start(
        userId: UUID,
        device: DeviceRegistration?,
        provider: OAuthProvider,
        now: Instant,
    ): UUID {
        val deviceId =
            device?.let { registration ->
                devices.register(registration, now).also { accountDevices.link(userId, it, now) }
            }
        val id = sessions.start(userId, deviceId, now)
        logs.record(userId, id, provider, now)
        return id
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
}
