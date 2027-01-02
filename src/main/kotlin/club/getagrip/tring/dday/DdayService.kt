package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.crypto.DdayCryptoException
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.notification.NotificationOccurrence
import club.getagrip.tring.notification.NotificationSnapshot
import club.getagrip.tring.notification.PushQueueRepository
import club.getagrip.tring.notification.pushZone
import club.getagrip.tring.notification.scheduledInstant
import club.getagrip.tring.time.StorageClock
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class DdayService(
    private val ddays: DdayRepository,
    private val authenticatedScope: AuthenticatedDdayScope,
    @Qualifier("holidayClock") private val calendar: Clock,
    private val clock: StorageClock,
    private val crypto: DdayNameCrypto,
    private val pushQueue: PushQueueRepository,
) {
    @Transactional
    fun create(request: DdayWriteRequest): DdayResponse {
        val userId = authenticatedScope.bind()
        val now = currentTime()
        val id = UUID.randomUUID()
        val name = requireName(request.name)
        val dday =
            StoredDday(
                id = id,
                userId = userId,
                name = crypto.encrypt(userId, id, name),
                nameFormat = DdayNameCrypto.ENCRYPTED,
                date = requireDate(request.date),
                createdAt = now,
                updatedAt = now,
                recurrence = request.recurrence?.validated(),
                notificationEnabled = request.notificationEnabled ?: false,
                targetTime = request.targetTime?.truncatedTo(ChronoUnit.MICROS),
            )
        try {
            ddays.insert(dday)
            if (dday.notificationEnabled) pushQueue.replace(dday, now)
        } catch (ex: DataIntegrityViolationException) {
            // Withdrawal may commit after bearer authentication. Check the specific owner FK
            // rather than re-reading the profile, or misclassifying another integrity failure.
            val cause = ex.mostSpecificCause as? PSQLException
            if (cause != null && cause.sqlState == PSQLState.FOREIGN_KEY_VIOLATION.state &&
                cause.serverErrorMessage?.constraint == "fk_dday_user"
            ) {
                throw AuthenticationRequiredException()
            }
            throw ex
        }
        return dday.toApiResponse(LocalDate.now(calendar), name)
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(
        page: Int,
        size: Int,
        sort: List<String>?,
        visibility: String = "visible",
        tagId: UUID? = null,
    ): DdayPageResponse {
        val index = requirePage(page)
        val pageSize = requirePageSize(size)
        val orders = parseDdaySort(sort)
        val filter = parseDdayVisibility(visibility)
        val userId = authenticatedScope.bind()
        val offset = index.toLong() * pageSize.toLong()
        val today = LocalDate.now(calendar)
        val (total, content) =
            if (orders.any { it.field == DdaySortField.NAME }) {
                // Sort the complete bounded owned set BEFORE pagination. Never sort ciphertext.
                val candidates = ddays.listOwned(userId, emptyList(), NAME_SORT_MAX + 1, 0, filter, tagId)
                if (candidates.size > NAME_SORT_MAX) {
                    throw DdayNameSortLimitException()
                }
                val sorted = candidates.map { toResponse(it, today) }.sortedWith(ddayResponseComparator(orders))
                val from = offset.coerceAtMost(sorted.size.toLong()).toInt()
                candidates.size.toLong() to sorted.subList(from, minOf(from + pageSize, sorted.size))
            } else {
                ddays.countOwned(userId, filter, tagId) to
                    ddays.listOwned(userId, orders, pageSize, offset, filter, tagId).map { toResponse(it, today) }
            }
        val totalPages = if (total == 0L) 0 else ((total + pageSize - 1) / pageSize).toInt()
        return DdayPageResponse(
            content = content,
            page = index,
            size = pageSize,
            totalElements = total,
            totalPages = totalPages,
            hasNext = (index + 1L) * pageSize < total,
        )
    }

    @Transactional(readOnly = true)
    fun listOwnedBetween(
        start: LocalDate,
        end: LocalDate,
    ): List<DdayResponse> {
        val userId = authenticatedScope.bind()
        val today = LocalDate.now(calendar)
        return ddays
            .listOwnedBetween(userId, start, end)
            .flatMap { dday ->
                val rule = dday.recurrence
                if (rule == null) {
                    listOf(toResponse(dday, today))
                } else {
                    val dates =
                        generateSequence(start) { it.plusDays(1) }
                            .takeWhile { it <= end }
                            .filter { rule.occursOn(dday.date, it) }
                            .toList()
                    if (dates.isEmpty()) {
                        emptyList()
                    } else {
                        val original = toResponse(dday, today)
                        dates.map { date -> original.copy(date = date, days = ChronoUnit.DAYS.between(today, date)) }
                    }
                }
            }.sortedWith(compareBy({ it.date }, { it.createdAt }, { it.id.toString() }))
    }

    @Transactional(readOnly = true)
    fun upcomingNotifications(days: Int): NotificationSnapshot {
        val owner = authenticatedScope.bind()
        val from = currentTime()
        val until = from.plus(Duration.ofDays(days.toLong()))
        val firstDate = from.atZone(pushZone).toLocalDate()
        val lastDate = until.atZone(pushZone).toLocalDate()
        val occurrences =
            ddays
                .listNotifiableOwnedBetween(owner, firstDate, lastDate)
                .flatMap { dday ->
                    val candidate = NotificationCandidate(dday.id, dday.date, dday.recurrence, dday.targetTime)
                    val dates =
                        if (dday.recurrence == null) {
                            sequenceOf(dday.date)
                        } else {
                            generateSequence(firstDate) { it.plusDays(1) }
                                .takeWhile { it <= lastDate }
                                .filter { dday.recurrence.occursOn(dday.date, it) }
                        }
                    val due =
                        dates
                            .map { date -> date to candidate.scheduledInstant(date) }
                            .filter { (_, scheduledAt) -> scheduledAt >= from && scheduledAt < until }
                            .toList()
                    if (due.isEmpty()) {
                        emptyList()
                    } else {
                        val name = decryptName(dday)
                        due.map { (date, scheduledAt) -> NotificationOccurrence(dday.id, date, scheduledAt, name) }
                    }
                }.sortedWith(compareBy({ it.scheduledAt }, { it.ddayId.toString() }))
        return NotificationSnapshot(from, until, occurrences)
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): DdayResponse =
        toResponse(ddays.findOwned(id, authenticatedScope.bind()) ?: throw DdayNotFoundException(), LocalDate.now(calendar))

    @Transactional
    fun update(
        id: UUID,
        request: DdayWriteRequest,
    ): DdayResponse {
        val userId = authenticatedScope.bind()
        val existing = ddays.findOwned(id, userId, lock = true) ?: throw DdayNotFoundException()
        val name = requireName(request.name)
        val updated =
            existing.copy(
                name = crypto.encrypt(userId, id, name),
                nameFormat = DdayNameCrypto.ENCRYPTED,
                date = requireDate(request.date),
                updatedAt = currentTime(),
                recurrence = if (request.recurrenceSpecified) request.recurrence?.validated() else existing.recurrence,
                notificationEnabled = request.notificationEnabled ?: existing.notificationEnabled,
                targetTime = if (request.targetTimeSpecified) request.targetTime?.truncatedTo(ChronoUnit.MICROS) else existing.targetTime,
            )
        if (!ddays.update(updated, request.recurrenceSpecified)) {
            throw DdayNotFoundException()
        }
        if ((updated.notificationEnabled || existing.notificationEnabled) &&
            (
                updated.notificationEnabled != existing.notificationEnabled || updated.targetTime != existing.targetTime ||
                    updated.date != existing.date || updated.recurrence != existing.recurrence
            )
        ) {
            pushQueue.replace(updated, updated.updatedAt)
        }
        return updated.toApiResponse(LocalDate.now(calendar), name)
    }

    @Transactional
    fun hide(id: UUID) = setHidden(id, true)

    @Transactional
    fun show(id: UUID) = setHidden(id, false)

    private fun setHidden(
        id: UUID,
        hidden: Boolean,
    ) {
        val userId = authenticatedScope.bind()
        // Serialize with ordinary edits; retrying the same requested state must not change updatedAt.
        val current = ddays.lockOwnedHidden(id, userId) ?: throw DdayNotFoundException()
        if (current != hidden && !ddays.updateHidden(id, userId, hidden, currentTime())) {
            throw DdayNotFoundException()
        }
    }

    @Transactional
    fun delete(id: UUID) {
        if (!ddays.deleteOwned(id, authenticatedScope.bind())) {
            throw DdayNotFoundException()
        }
    }

    private fun toResponse(
        dday: StoredDday,
        today: LocalDate,
    ): DdayResponse = dday.toApiResponse(today, decryptName(dday))

    private fun decryptName(dday: StoredDday): String =
        when (dday.nameFormat) {
            DdayNameCrypto.LEGACY -> dday.name
            DdayNameCrypto.ENCRYPTED -> crypto.decrypt(dday.userId, dday.id, dday.name)
            else -> throw DdayCryptoException()
        }

    private fun currentTime(): Instant = clock.instant()

    private fun requireName(raw: String?): String {
        val violation = ddayNameError(raw)
        if (violation != null) {
            throw InvalidDdayNameException(violation)
        }
        return checkNotNull(raw).trim()
    }

    private fun requireDate(date: LocalDate?): LocalDate = date ?: throw DdayDateRequiredException()

    private companion object {
        const val NAME_SORT_MAX = 10_000
    }
}
