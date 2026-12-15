package club.getagrip.dday.dday

import club.getagrip.dday.auth.AuthRejectedException
import club.getagrip.dday.auth.AuthService
import club.getagrip.dday.time.StorageClock
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Service
class DdayService(
    private val ddays: DdayRepository,
    private val authService: AuthService,
    @Qualifier("holidayClock") private val calendar: Clock,
    private val clock: StorageClock,
) {
    @Transactional
    fun create(request: DdayWriteRequest): DdayResponse {
        val userId = currentUserId()
        val now = currentTime()
        val date = requireDate(request.date)
        val dday =
            StoredDday(
                id = UUID.randomUUID(),
                userId = userId,
                name = requireName(request.name),
                date = date,
                startDate = requireStartDate(request, date),
                repeat = request.repeat ?: DdayRepeat.NONE,
                hidden = request.hidden ?: false,
                createdAt = now,
                updatedAt = now,
            )
        validateRecurringRange(dday)
        ddays.insert(dday)
        return dday.toApiResponse(calendar)
    }

    @Transactional(readOnly = true)
    fun list(
        page: Int,
        size: Int,
        sort: List<String>?,
        visibility: String? = null,
        includeHidden: Boolean = false,
        tagId: UUID? = null,
    ): DdayPageResponse {
        val index = requirePage(page)
        val pageSize = requirePageSize(size)
        val orders = parseDdaySort(sort)
        val userId = currentUserId()
        val hidden = visibilityFilter(visibility, includeHidden)
        val total = ddays.countOwned(userId, hidden, tagId)
        val offset = index.toLong() * pageSize.toLong()
        val rows = ddays.listOwned(userId, orders, pageSize, offset, hidden, tagId)
        val totalPages = if (total == 0L) 0 else ((total + pageSize - 1) / pageSize).toInt()
        return DdayPageResponse(
            content = rows.map { it.toApiResponse(calendar) },
            page = index,
            size = pageSize,
            totalElements = total,
            totalPages = totalPages,
            hasNext = (index + 1L) * pageSize < total,
        )
    }

    @Transactional(readOnly = true)
    fun listOwnedBetween(
        userId: UUID,
        start: LocalDate,
        end: LocalDate,
    ): List<DdayResponse> =
        ddays
            .listOwnedBetween(userId, start, end)
            .flatMap { it.occurrences(start, end) }
            .sortedWith(compareBy(StoredDday::date, StoredDday::createdAt, StoredDday::id))
            .map { it.toApiResponse(calendar) }

    @Transactional(readOnly = true)
    fun get(id: UUID): DdayResponse = (ddays.findOwned(id, currentUserId()) ?: throw notFound()).toApiResponse(calendar)

    @Transactional
    fun update(
        id: UUID,
        request: DdayWriteRequest,
    ): DdayResponse {
        val userId = currentUserId()
        val existing = ddays.findOwned(id, userId) ?: throw notFound()
        val date = requireDate(request.date)
        val updated =
            existing.copy(
                name = requireName(request.name),
                date = date,
                startDate = requireStartDate(request, date, existing.startDate),
                repeat = request.repeat ?: existing.repeat,
                hidden = request.hidden ?: existing.hidden,
                updatedAt = currentTime(),
            )
        validateRecurringRange(updated)
        if (!ddays.update(updated)) {
            throw notFound()
        }
        return updated.toApiResponse(calendar)
    }

    @Transactional
    fun delete(id: UUID) {
        if (!ddays.deleteOwned(id, currentUserId())) {
            throw notFound()
        }
    }

    private fun visibilityFilter(
        visibility: String?,
        includeHidden: Boolean,
    ): Boolean? =
        when (visibility) {
            null -> if (includeHidden) null else false
            "visible" -> false
            "hidden" -> true
            "all" -> null
            else -> throw AuthRejectedException(HttpStatus.BAD_REQUEST, "visibility must be visible, hidden, or all")
        }

    private fun currentUserId(): UUID = authService.currentUser().id

    private fun currentTime(): Instant = clock.instant()

    private fun requireName(raw: String?): String {
        val message = ddayNameError(raw)
        if (message != null) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "name $message")
        }
        return checkNotNull(raw).trim()
    }

    private fun requireDate(date: LocalDate?): LocalDate = date ?: throw AuthRejectedException(HttpStatus.BAD_REQUEST, "date is required")

    private fun requireStartDate(
        request: DdayWriteRequest,
        date: LocalDate,
        previous: LocalDate? = null,
    ): LocalDate? {
        if (request.clearStartDate && request.startDate != null) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "startDate conflicts with clearStartDate")
        }
        val start = if (request.clearStartDate) null else request.startDate ?: previous
        if (start != null && start.isAfter(date)) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "startDate must not be after date")
        }
        return start
    }

    private fun validateRecurringRange(dday: StoredDday) {
        if (dday.repeat != DdayRepeat.NONE && dday.durationDays() > 365) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "repeating date ranges may be at most 366 days")
        }
    }

    private fun notFound(): AuthRejectedException = AuthRejectedException(HttpStatus.NOT_FOUND, NOT_FOUND)

    private companion object {
        const val NOT_FOUND = "D-Day was not found"
    }
}
