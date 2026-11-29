package club.getagrip.dday.dday

import club.getagrip.dday.auth.AuthRejectedException
import club.getagrip.dday.auth.AuthService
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
) {
    private val clock: Clock = Clock.systemUTC()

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
        return dday.toResponse()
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
        val total = ddays.countOwned(userId)
        val offset = index.toLong() * pageSize.toLong()
        val rows = ddays.listOwned(userId, orders, pageSize, offset)
        val totalPages = if (total == 0L) 0 else ((total + pageSize - 1) / pageSize).toInt()
        return DdayPageResponse(
            content = rows.map { it.toResponse() },
            page = index,
            size = pageSize,
            totalElements = total,
            totalPages = totalPages,
            hasNext = (index + 1L) * pageSize < total,
        )
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): DdayResponse = (ddays.findOwned(id, currentUserId()) ?: throw notFound()).toResponse()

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
        return updated.toResponse()
    }

    @Transactional
    fun delete(id: UUID) {
        if (!ddays.deleteOwned(id, currentUserId())) {
            throw notFound()
        }
    }

    private fun currentUserId(): UUID = authService.currentUser().id

    private fun currentTime(): Instant = Instant.ofEpochMilli(clock.instant().toEpochMilli())

    private fun requireName(raw: String?): String {
        val message = ddayNameError(raw)
        if (message != null) {
            throw AuthRejectedException(HttpStatus.BAD_REQUEST, "name $message")
        }
        return checkNotNull(raw).trim()
    }

    private fun requireDate(date: LocalDate?): LocalDate = date ?: throw AuthRejectedException(HttpStatus.BAD_REQUEST, "date is required")

    private fun notFound(): AuthRejectedException = AuthRejectedException(HttpStatus.NOT_FOUND, NOT_FOUND)

    private fun StoredDday.toResponse(): DdayResponse =
        DdayResponse(
            id = id,
            name = name,
            date = date,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )

    private companion object {
        const val NOT_FOUND = "D-Day was not found"
    }
}
