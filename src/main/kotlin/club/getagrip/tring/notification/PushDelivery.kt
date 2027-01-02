package club.getagrip.tring.notification
import club.getagrip.tring.auth.TransactionUserScope
import club.getagrip.tring.dday.DdayRepository
import club.getagrip.tring.dday.NotificationCandidate
import club.getagrip.tring.time.StorageClock
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

internal data class PushClaim(
    val owner: UUID,
    val dday: UUID,
    val device: UUID,
    val date: LocalDate,
    val claimId: UUID,
    val target: String,
    val kind: PushTargetKind,
    val session: UUID,
    val attempts: Int,
    val expiresAt: Instant,
) {
    override fun toString(): String = "PushClaim([redacted])"
}

internal enum class SendOutcome { SENT, RETRY, INVALID, FAILED }

internal val pushZone: ZoneId = ZoneId.of("Asia/Seoul")
internal val pushDefaultTime: LocalTime = LocalTime.MIDNIGHT

internal fun NotificationCandidate.scheduledInstant(date: LocalDate): Instant =
    date.atTime(time ?: pushDefaultTime).atZone(pushZone).toInstant()

internal fun NotificationCandidate.dueUntil(
    date: LocalDate,
    now: Instant,
): Instant? {
    if (!(recurrence?.occursOn(this.date, date) ?: (this.date == date))) return null
    val due = scheduledInstant(date)
    val expiry = minOf(due.plusSeconds(900), date.plusDays(1).atStartOfDay(pushZone).toInstant())
    return expiry.takeIf { now >= due && now < it }
}

@Service
class PushDelivery(
    private val deliveries: PushDeliveryRepository,
    private val scope: TransactionUserScope,
    private val ddays: DdayRepository,
    private val queue: PushQueueRepository,
    private val clock: StorageClock,
) {
    internal fun due(): List<DuePushJob> = queue.due()

    internal fun cleanup() {
        deliveries.cleanup()
    }

    @Transactional
    internal fun claim(
        owner: UUID,
        dday: UUID,
    ): List<PushClaim> {
        scope.bind(owner)
        val now = clock.instant()
        if (!deliveries.lockOwner(owner)) return emptyList()
        val candidate = ddays.notificationCandidate(owner, dday, lock = true) ?: return emptyList()
        var job = queue.lock(owner, dday) ?: return emptyList()
        job.recalculateFrom?.let { changedAt ->
            val rebuilt = candidate.nextOccurrence(changedAt)
            queue.save(owner, dday, rebuilt)
            job = rebuilt ?: return emptyList()
        }
        if (now < job.nextCheckAt) return emptyList()
        val expiry = candidate.dueUntil(job.date, now)
        if (expiry == null) {
            queue.save(owner, dday, candidate.nextOccurrence(now, job.date))
            return emptyList()
        }
        val subscriptions = deliveries.activeTargets(owner, now)
        if (subscriptions.isEmpty()) {
            queue.save(owner, dday, candidate.nextOccurrence(now, job.date))
            return emptyList()
        }
        val claims = mutableListOf<PushClaim>()
        for (target in subscriptions) {
            val id = UUID.randomUUID()
            val attempts = deliveries.claim(owner, dday, target.device, job.date, id, now) ?: continue
            claims += PushClaim(owner, dday, target.device, job.date, id, target.value, target.kind, target.session, attempts, expiry)
            if (claims.size >= 5) break
        }
        if (claims.isNotEmpty()) {
            queue.defer(owner, dday, minOf(now.plusSeconds(5), expiry))
        } else {
            val pending = deliveries.hasPending(owner, dday, job.date)
            if (pending) {
                queue.defer(owner, dday, minOf(now.plusSeconds(30), expiry))
            } else {
                queue.save(owner, dday, candidate.nextOccurrence(now, job.date))
            }
        }
        return claims
    }

    @Transactional
    internal fun stillCurrent(claim: PushClaim): Boolean {
        scope.bind(claim.owner)
        val now = clock.instant()
        val current = ddays.notificationCandidate(claim.owner, claim.dday, lock = true)
        val job = queue.lock(claim.owner, claim.dday)
        return job?.recalculateFrom == null && job?.date == claim.date && current?.dueUntil(claim.date, now) == claim.expiresAt &&
            deliveries.activeTargets(claim.owner, now).any {
                it.device == claim.device && it.session == claim.session &&
                    it.value == claim.target &&
                    it.kind == claim.kind
            }
    }

    @Transactional
    internal fun finish(
        claim: PushClaim,
        outcome: SendOutcome,
    ) {
        scope.bind(claim.owner)
        val next = clock.instant().plusSeconds(if (claim.attempts == 1) 60 else 120)
        val state =
            when {
                outcome == SendOutcome.SENT -> "SENT"
                outcome == SendOutcome.RETRY && claim.attempts < 3 && next < claim.expiresAt -> "RETRY"
                else -> "FAILED"
            }
        val changed = deliveries.finish(claim, state, next)
        if (changed && outcome == SendOutcome.INVALID) deliveries.invalidate(claim)
    }
}
