package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthenticationRequiredException
import club.getagrip.tring.crypto.DdayCryptoException
import club.getagrip.tring.crypto.DdayNameCrypto
import club.getagrip.tring.time.StorageClock
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Service
class DdayService(
    private val ddays: DdayRepository,
    private val authenticatedScope: AuthenticatedDdayScope,
    @Qualifier("holidayClock") private val calendar: Clock,
    private val clock: StorageClock,
    private val crypto: DdayNameCrypto,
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
            )
        try {
            ddays.insert(dday)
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
    ): DdayPageResponse {
        val index = requirePage(page)
        val pageSize = requirePageSize(size)
        val orders = parseDdaySort(sort)
        val userId = authenticatedScope.bind()
        val offset = index.toLong() * pageSize.toLong()
        val today = LocalDate.now(calendar)
        val (total, content) =
            if (orders.any { it.field == DdaySortField.NAME }) {
                // Sort the complete bounded owned set BEFORE pagination. Never sort ciphertext.
                val candidates = ddays.listOwned(userId, emptyList(), NAME_SORT_MAX + 1, 0)
                if (candidates.size > NAME_SORT_MAX) {
                    throw DdayNameSortLimitException()
                }
                val sorted = candidates.map { toResponse(it, today) }.sortedWith(ddayResponseComparator(orders))
                val from = offset.coerceAtMost(sorted.size.toLong()).toInt()
                candidates.size.toLong() to sorted.subList(from, minOf(from + pageSize, sorted.size))
            } else {
                ddays.countOwned(userId) to ddays.listOwned(userId, orders, pageSize, offset).map { toResponse(it, today) }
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
        return ddays.listOwnedBetween(userId, start, end).map { toResponse(it, today) }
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
        val existing = ddays.findOwned(id, userId) ?: throw DdayNotFoundException()
        val name = requireName(request.name)
        val updated =
            existing.copy(
                name = crypto.encrypt(userId, id, name),
                nameFormat = DdayNameCrypto.ENCRYPTED,
                date = requireDate(request.date),
                updatedAt = currentTime(),
            )
        if (!ddays.update(updated)) {
            throw DdayNotFoundException()
        }
        return updated.toApiResponse(LocalDate.now(calendar), name)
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
    ): DdayResponse {
        val name =
            when (dday.nameFormat) {
                DdayNameCrypto.LEGACY -> dday.name
                DdayNameCrypto.ENCRYPTED -> crypto.decrypt(dday.userId, dday.id, dday.name)
                else -> throw DdayCryptoException()
            }
        return dday.toApiResponse(today, name)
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
