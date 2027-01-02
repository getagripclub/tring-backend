package club.getagrip.tring.notification

import club.getagrip.tring.dday.NotificationCandidate
import club.getagrip.tring.dday.StoredDday
import club.getagrip.tring.time.StoredInstants
import club.getagrip.tring.time.utcInstant
import club.getagrip.tring.time.utcInstantOrNull
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal data class PushJob(
    val date: LocalDate,
    val scheduledAt: Instant,
    val nextCheckAt: Instant,
    val recalculateFrom: Instant? = null,
)

internal data class DuePushJob(
    val owner: UUID,
    val dday: UUID,
)

internal fun NotificationCandidate.nextOccurrence(
    now: Instant,
    after: LocalDate? = null,
): PushJob? {
    val from = maxOf(now.atZone(pushZone).toLocalDate(), after?.plusDays(1) ?: LocalDate.MIN)
    val rule = recurrence
    val start = if (rule == null) date else maxOf(from, rule.startDate ?: LocalDate.MIN)
    val dates =
        if (rule == null) {
            sequenceOf(start)
        } else {
            generateSequence(start) {
                it.takeIf { day -> day < LocalDate.MAX }?.plusDays(1)
            }.take(8 * 366 + 1)
        }
    val end = rule?.endDate
    return dates
        .takeWhile { end == null || it <= end }
        .filter { it >= from && (rule?.occursOn(date, it) ?: (it == date)) }
        .map { day ->
            val instant = day.atTime(time ?: pushDefaultTime).atZone(pushZone).toInstant()
            PushJob(day, instant, instant)
        }.firstOrNull { it.scheduledAt >= now }
}

@Repository
class PushQueueRepository(
    private val jdbc: JdbcClient,
    private val instants: StoredInstants,
) {
    fun replace(
        dday: StoredDday,
        now: Instant,
    ) {
        val upcoming =
            if (dday.notificationEnabled) {
                NotificationCandidate(
                    dday.id,
                    dday.date,
                    dday.recurrence,
                    dday.targetTime,
                ).nextOccurrence(now)
            } else {
                null
            }
        save(dday.userId, dday.id, upcoming)
    }

    internal fun due(): List<DuePushJob> =
        jdbc
            .sql("SELECT owner_id,schedule_id FROM push_due_jobs()")
            .query { rs, _ -> DuePushJob(rs.getObject("owner_id", UUID::class.java), rs.getObject("schedule_id", UUID::class.java)) }
            .list()

    internal fun nextCheckAt(): Instant? =
        jdbc
            .sql("SELECT next_check_at FROM push_next_job_time()")
            .query { rs, _ -> rs.utcInstant("next_check_at") }
            .optional()
            .orElse(null)

    internal fun lock(
        owner: UUID,
        dday: UUID,
    ): PushJob? =
        jdbc
            .sql(
                "SELECT occurrence_date,scheduled_at,next_check_at,recalculate_from FROM dday_push_job WHERE user_id=:owner AND dday_id=:dday FOR UPDATE",
            ).param("owner", owner)
            .param("dday", dday)
            .query {
                rs,
                _,
                ->
                PushJob(
                    rs.getObject("occurrence_date", LocalDate::class.java),
                    rs.utcInstant("scheduled_at"),
                    rs.utcInstant("next_check_at"),
                    rs.utcInstantOrNull("recalculate_from"),
                )
            }.optional()
            .orElse(null)

    internal fun defer(
        owner: UUID,
        dday: UUID,
        next: Instant,
    ) {
        jdbc
            .sql("UPDATE dday_push_job SET next_check_at=:next WHERE user_id=:owner AND dday_id=:dday")
            .param("next", instants.bind(next))
            .param("owner", owner)
            .param("dday", dday)
            .update()
    }

    internal fun save(
        owner: UUID,
        dday: UUID,
        job: PushJob?,
    ) {
        if (job == null) {
            jdbc
                .sql("DELETE FROM dday_push_job WHERE user_id=:owner AND dday_id=:dday")
                .param("owner", owner)
                .param("dday", dday)
                .update()
            return
        }
        jdbc
            .sql(
                """
                INSERT INTO dday_push_job (dday_id,user_id,occurrence_date,scheduled_at,next_check_at)
                VALUES (:dday,:owner,:date,:scheduled,:next)
                ON CONFLICT (dday_id) DO UPDATE SET occurrence_date=EXCLUDED.occurrence_date,
                    scheduled_at=EXCLUDED.scheduled_at,next_check_at=EXCLUDED.next_check_at,recalculate_from=NULL
                """.trimIndent(),
            ).param("owner", owner)
            .param("dday", dday)
            .param("date", job.date)
            .param("scheduled", instants.bind(job.scheduledAt))
            .param("next", instants.bind(job.nextCheckAt))
            .update()
    }
}
