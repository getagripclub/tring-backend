package club.getagrip.tring.dday

import club.getagrip.tring.auth.AuthRejectedException
import org.springframework.http.HttpStatus

internal const val DDAY_PAGE_SIZE_DEFAULT = 20
internal const val DDAY_PAGE_SIZE_MAX = 100

internal enum class DdaySortField(
    val apiName: String,
    val column: String?,
) {
    DATE("date", "target_date"),
    NAME("name", null),
    CREATED_AT("createdAt", "created_at"),
    UPDATED_AT("updatedAt", "updated_at"),
}

internal enum class SortDirection {
    ASC,
    DESC,
}

internal data class DdayOrder(
    val field: DdaySortField,
    val direction: SortDirection,
)

internal fun requirePage(page: Int): Int {
    if (page < 0) {
        throw AuthRejectedException(HttpStatus.BAD_REQUEST, "page must be zero or greater")
    }
    return page
}

internal fun requirePageSize(size: Int): Int {
    if (size < 1) {
        throw AuthRejectedException(HttpStatus.BAD_REQUEST, "size must be at least 1")
    }
    return minOf(size, DDAY_PAGE_SIZE_MAX)
}

private val defaultOrder = listOf(DdayOrder(DdaySortField.DATE, SortDirection.ASC))

internal fun parseDdaySort(raw: List<String>?): List<DdayOrder> {
    if (raw.isNullOrEmpty()) {
        return defaultOrder
    }
    val orders = mutableListOf<DdayOrder>()
    val seen = mutableSetOf<DdaySortField>()
    for (value in raw) {
        orders += parseOneSort(value, seen)
    }
    return orders
}

/**
 * Column identifiers and direction keywords are string literals chosen from the whitelist.
 * The returned text is safe to interpolate into ORDER BY.
 */
internal fun ddayOrderBy(orders: List<DdayOrder>): String {
    val applied = orders.ifEmpty { defaultOrder }
    val columns =
        applied.joinToString(", ") { order ->
            val column = checkNotNull(order.field.column) { "Name sorting requires plaintext in the application" }
            "$column ${order.direction.name}"
        }
    return "$columns, id ASC"
}

private fun parseOneSort(
    value: String,
    seen: MutableSet<DdaySortField>,
): DdayOrder {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) {
        throw badRequest("sort is invalid")
    }
    val parts = trimmed.split(',')
    if (parts.size !in 1..2) {
        throw badRequest("sort is invalid")
    }
    val property = parts[0].trim()
    val field = DdaySortField.entries.firstOrNull { it.apiName == property } ?: throw badRequest("sort field is not allowed")
    val direction =
        if (parts.size == 1) {
            SortDirection.ASC
        } else {
            sortDirection(parts[1])
        }
    if (!seen.add(field)) {
        throw badRequest("sort field ${field.apiName} is duplicated")
    }
    return DdayOrder(field, direction)
}

private fun sortDirection(raw: String): SortDirection {
    val token = raw.trim()
    return when (token.lowercase()) {
        "asc" -> SortDirection.ASC
        "desc" -> SortDirection.DESC
        "" -> throw badRequest("sort is invalid")
        else -> throw badRequest("sort direction is invalid")
    }
}

private fun badRequest(message: String): AuthRejectedException = AuthRejectedException(HttpStatus.BAD_REQUEST, message)

/** PostgreSQL UUID ordering is unsigned byte order; UUID text has the same ordering.
 * Names use Unicode code-point order, independent of the database locale. */
internal fun ddayResponseComparator(orders: List<DdayOrder>): Comparator<DdayResponse> =
    Comparator { a, b ->
        for (order in orders) {
            val comparison =
                when (order.field) {
                    DdaySortField.DATE -> a.date.compareTo(b.date)
                    DdaySortField.NAME -> compareNames(a.name, b.name)
                    DdaySortField.CREATED_AT -> a.createdAt.compareTo(b.createdAt)
                    DdaySortField.UPDATED_AT -> a.updatedAt.compareTo(b.updatedAt)
                }
            if (comparison != 0) return@Comparator if (order.direction == SortDirection.ASC) comparison else -comparison
        }
        a.id.toString().compareTo(b.id.toString())
    }

private fun compareNames(
    a: String,
    b: String,
): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val left = a.codePointAt(i)
        val right = b.codePointAt(j)
        if (left != right) return left.compareTo(right)
        i += Character.charCount(left)
        j += Character.charCount(right)
    }
    return (a.length - i).compareTo(b.length - j)
}
