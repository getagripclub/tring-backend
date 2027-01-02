package club.getagrip.tring.notification
import club.getagrip.tring.time.StoredInstants
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal data class PushTarget(
    val device: UUID,
    val session: UUID,
    val value: String,
    val kind: PushTargetKind,
) {
    override fun toString(): String = "PushTarget([redacted])"
}

@Repository
class PushDeliveryRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    internal fun lockOwner(owner: UUID): Boolean =
        jdbc
            .sql("SELECT id FROM app_user WHERE id=:owner FOR KEY SHARE")
            .param("owner", owner)
            .query(UUID::class.java)
            .optional()
            .isPresent

    internal fun claim(
        owner: UUID,
        dday: UUID,
        device: UUID,
        date: LocalDate,
        id: UUID,
        now: Instant,
    ): Int? =
        jdbc
            .sql(
                """
                INSERT INTO dday_push_delivery (user_id,dday_id,device_id,occurrence_date,state,attempts,claim_id,next_attempt_at)
                VALUES (:owner,:dday,:device,:date,'CLAIMED',1,:claim,:now)
                ON CONFLICT (dday_id,device_id,occurrence_date) DO UPDATE
                SET state='CLAIMED',attempts=dday_push_delivery.attempts+1,claim_id=EXCLUDED.claim_id
                WHERE dday_push_delivery.state='RETRY' AND dday_push_delivery.attempts < 3
                  AND dday_push_delivery.next_attempt_at <= :now
                RETURNING attempts
                """.trimIndent(),
            ).param("owner", owner)
            .param("dday", dday)
            .param("device", device)
            .param("date", date)
            .param("claim", id)
            .param("now", instants.bind(now))
            .query(Int::class.java)
            .optional()
            .orElse(null)

    internal fun hasPending(
        owner: UUID,
        dday: UUID,
        date: LocalDate,
    ): Boolean =
        jdbc
            .sql(
                """
                SELECT EXISTS (SELECT 1 FROM dday_push_delivery
                    WHERE user_id=:owner AND dday_id=:dday AND occurrence_date=:date AND state IN ('CLAIMED','RETRY'))
                """.trimIndent(),
            ).param("owner", owner)
            .param("dday", dday)
            .param("date", date)
            .query(Boolean::class.java)
            .single()

    internal fun expirePending(
        owner: UUID,
        dday: UUID,
        date: LocalDate,
        now: Instant,
    ): Int =
        jdbc
            .sql(
                "UPDATE dday_push_delivery SET state='FAILED',next_attempt_at=:now " +
                    "WHERE user_id=:owner AND dday_id=:dday AND occurrence_date=:date AND state IN ('CLAIMED','RETRY')",
            ).param("owner", owner)
            .param("dday", dday)
            .param("date", date)
            .param("now", instants.bind(now))
            .update()

    internal fun finish(
        claim: PushClaim,
        state: String,
        next: Instant,
    ): Boolean =
        jdbc
            .sql(
                "UPDATE dday_push_delivery SET state=:state,next_attempt_at=:next WHERE user_id=:owner AND dday_id=:dday AND device_id=:device AND occurrence_date=:date AND claim_id=:claim AND state='CLAIMED'",
            ).param("state", state)
            .param("next", instants.bind(next))
            .param("owner", claim.owner)
            .param("dday", claim.dday)
            .param("device", claim.device)
            .param("date", claim.date)
            .param("claim", claim.claimId)
            .update() == 1

    internal fun invalidate(claim: PushClaim) {
        jdbc
            .sql(
                "DELETE FROM device_push_subscription WHERE user_id=:owner AND device_id=:device AND session_id=:session AND target=:target AND target_kind=:kind",
            ).param("owner", claim.owner)
            .param("device", claim.device)
            .param("session", claim.session)
            .param("target", claim.target)
            .param("kind", claim.kind.name)
            .update()
    }

    internal fun activeTargets(
        owner: UUID,
        now: Instant,
    ): List<PushTarget> =
        jdbc
            .sql(
                """
                SELECT p.device_id,p.session_id,p.target,p.target_kind
                FROM device_push_subscription p JOIN login_session s ON s.id=p.session_id AND s.user_id=p.user_id AND s.device_id=p.device_id
                WHERE p.user_id=:owner AND s.revoked_at IS NULL
                  AND EXISTS (SELECT 1 FROM device_push_session d WHERE d.device_id=s.device_id AND d.session_id=s.id AND d.user_id=s.user_id)
                  AND EXISTS (SELECT 1 FROM refresh_token rt WHERE rt.user_id=s.user_id AND rt.family_id=s.id
                    AND rt.revoked_at IS NULL AND rt.expires_at > :now)
                """.trimIndent(),
            ).param("owner", owner)
            .param("now", instants.bind(now))
            .query {
                rs,
                _,
                ->
                PushTarget(
                    rs.getObject("device_id", UUID::class.java),
                    rs.getObject("session_id", UUID::class.java),
                    rs.getString("target"),
                    PushTargetKind.valueOf(rs.getString("target_kind")),
                )
            }.list()

    internal fun cleanup() {
        jdbc.sql("SELECT cleanup_push_deliveries()").query(Long::class.java).single()
    }
}
