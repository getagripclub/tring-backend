package club.getagrip.tring.dday

// Fixed internal predicates, never interpolated request text.
internal enum class DdayVisibility(
    val apiName: String,
    val sqlFilter: String,
) {
    VISIBLE("visible", "AND NOT hidden"),
    HIDDEN("hidden", "AND hidden"),
    ALL("all", ""),
}

internal fun parseDdayVisibility(raw: String): DdayVisibility =
    DdayVisibility.entries.firstOrNull { it.apiName == raw } ?: throw InvalidDdayVisibilityException()
