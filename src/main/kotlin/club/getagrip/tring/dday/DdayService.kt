package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthRejectedException
import club.getagrip.tring.auth.AuthService
import club.getagrip.tring.crypto.DdayCryptoException
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.time.StorageClock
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
    private val crypto: DdayNameCrypto,
) {
    @Transactional
    fun create(request: DdayWriteRequest): DdayResponse {
        val userId = currentUserId()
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
            )
        ddays.insert(dday)
        return dday.toApiResponse(calendar, name)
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
        val (total, content) =
            if (orders.any { it.field == DdaySortField.NAME }) {
                // Sort the complete bounded owned set BEFORE pagination. Never sort ciphertext.
                val candidates = ddays.listOwned(userId, emptyList(), NAME_SORT_MAX + 1, 0)
                if (candidates.size > NAME_SORT_MAX) {
                    throw AuthRejectedException(HttpStatus.UNPROCESSABLE_CONTENT, "Too many D-Days for name sorting; use date sorting")
                }
                val sorted = candidates.map(::toResponse).sortedWith(ddayResponseComparator(orders))
                val from = offset.coerceAtMost(sorted.size.toLong()).toInt()
                candidates.size.toLong() to sorted.subList(from, minOf(from + pageSize, sorted.size))
            } else {
                ddays.countOwned(userId) to ddays.listOwned(userId, orders, pageSize, offset).map(::toResponse)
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
        userId: UUID,
        start: LocalDate,
        end: LocalDate,
    ): List<DdayResponse> = ddays.listOwnedBetween(userId, start, end).map(::toResponse)

    @Transactional(readOnly = true)
    fun get(id: UUID): DdayResponse = toResponse(ddays.findOwned(id, currentUserId()) ?: throw notFound())

    @Transactional
    fun update(
        id: UUID,
        request: DdayWriteRequest,
    ): DdayResponse {
        val userId = currentUserId()
        val existing = ddays.findOwned(id, userId) ?: throw notFound()
        val name = requireName(request.name)
        val updated =
            existing.copy(
                name = crypto.encrypt(userId, id, name),
                nameFormat = DdayNameCrypto.ENCRYPTED,
                date = requireDate(request.date),
                updatedAt = currentTime(),
            )
        if (!ddays.update(updated)) {
            throw notFound()
        }
        return updated.toApiResponse(calendar, name)
    }

    @Transactional
    fun delete(id: UUID) {
        if (!ddays.deleteOwned(id, currentUserId())) {
            throw notFound()
        }
    }

    private fun toResponse(dday: StoredDday): DdayResponse {
        val name =
            when (dday.nameFormat) {
                DdayNameCrypto.LEGACY -> dday.name
                DdayNameCrypto.ENCRYPTED -> crypto.decrypt(dday.userId, dday.id, dday.name)
                else -> throw DdayCryptoException()
            }
        return dday.toApiResponse(calendar, name)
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

    private fun notFound(): AuthRejectedException = AuthRejectedException(HttpStatus.NOT_FOUND, NOT_FOUND)

    private companion object {
        const val NAME_SORT_MAX = 10_000
        const val NOT_FOUND = "D-Day was not found"
    }
}
