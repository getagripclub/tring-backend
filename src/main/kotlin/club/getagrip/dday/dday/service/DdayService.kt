package club.getagrip.dday.dday.service

import club.getagrip.dday.auth.service.AuthService
import club.getagrip.dday.common.error.RequestRejectedException
import club.getagrip.dday.common.time.StorageClock
import club.getagrip.dday.dday.domain.StoredDday
import club.getagrip.dday.dday.dto.DdayPageResponse
import club.getagrip.dday.dday.dto.DdayResponse
import club.getagrip.dday.dday.dto.DdayWriteRequest
import club.getagrip.dday.dday.dto.ddayNameError
import club.getagrip.dday.dday.dto.toApiResponse
import club.getagrip.dday.dday.repository.DdayRepository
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
        val dday =
            StoredDday(
                id = UUID.randomUUID(),
                userId = userId,
                name = requireName(request.name),
                date = requireDate(request.date),
                createdAt = now,
                updatedAt = now,
            )
        ddays.insert(dday)
        return dday.toApiResponse(calendar)
    }

    @Transactional(readOnly = true)
    fun list(
        page: Int,
        size: Int,
        sort: List<String>?,
    ): DdayPageResponse {
        val index = requirePage(page)
        val pageSize = requirePageSize(size)
        val orders = parseDdaySort(sort)
        val userId = currentUserId()
        val offset = index.toLong() * pageSize.toLong()
        val pageRows = ddays.listOwned(userId, ddayOrderBy(orders), pageSize, offset)
        val total = pageRows.total
        val totalPages = if (total == 0L) 0 else ((total + pageSize - 1) / pageSize).toInt()
        return DdayPageResponse(
            content = pageRows.rows.map { it.toApiResponse(calendar) },
            page = index,
            size = pageSize,
            totalElements = total,
            totalPages = totalPages,
            hasNext = (index + 1L) * pageSize < total,
        )
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): DdayResponse = (ddays.findOwned(id, currentUserId()) ?: throw notFound()).toApiResponse(calendar)

    @Transactional
    fun update(
        id: UUID,
        request: DdayWriteRequest,
    ): DdayResponse {
        val userId = currentUserId()
        val existing = ddays.findOwned(id, userId) ?: throw notFound()
        val updated =
            existing.copy(
                name = requireName(request.name),
                date = requireDate(request.date),
                updatedAt = currentTime(),
            )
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

    private fun currentUserId(): UUID = authService.currentUserId()

    private fun currentTime(): Instant = clock.instant()

    private fun requireName(raw: String?): String {
        val message = ddayNameError(raw)
        if (message != null) {
            throw RequestRejectedException(HttpStatus.BAD_REQUEST, "name $message")
        }
        return checkNotNull(raw).trim()
    }

    private fun requireDate(date: LocalDate?): LocalDate =
        date ?: throw RequestRejectedException(HttpStatus.BAD_REQUEST, "date is required")

    private fun notFound(): RequestRejectedException = RequestRejectedException(HttpStatus.NOT_FOUND, NOT_FOUND)

    private companion object {
        const val NOT_FOUND = "D-Day was not found"
    }
}
