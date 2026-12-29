package club.getagrip.tring.dday

import com.fasterxml.jackson.annotation.JsonInclude
import tools.jackson.core.JsonParser
import tools.jackson.databind.DatabindException
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

enum class RecurrenceFrequency {
    WEEKLY,
    MONTHLY,
    YEARLY,
}

@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonDeserialize(using = DdayRecurrenceDeserializer::class)
data class DdayRecurrence(
    val frequency: RecurrenceFrequency,
    val interval: Int? = null,
    val weekdays: Set<DayOfWeek>? = null,
    val dayOfMonth: Int? = null,
    val ordinal: Int? = null,
    val weekday: DayOfWeek? = null,
    val month: Int? = null,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
) {
    fun validated(): DdayRecurrence {
        if (startDate != null && endDate != null && startDate > endDate) throw InvalidDdayRecurrenceException()
        val valid =
            when (frequency) {
                RecurrenceFrequency.WEEKLY -> {
                    (interval == null || interval == 1 || interval == 2) && !weekdays.isNullOrEmpty() &&
                        dayOfMonth == null && ordinal == null && weekday == null && month == null
                }

                RecurrenceFrequency.MONTHLY -> {
                    interval == null && weekdays == null && month == null &&
                        (
                            (dayOfMonth != null && dayOfMonth in 1..31 && ordinal == null && weekday == null) ||
                                (dayOfMonth == null && (ordinal != null && (ordinal in 1..5 || ordinal == -1)) && weekday != null)
                        )
                }

                RecurrenceFrequency.YEARLY -> {
                    interval == null && weekdays == null && ordinal == null && weekday == null &&
                        month != null && month in 1..12 && dayOfMonth != null && dayOfMonth in 1..Month.of(month).maxLength()
                }
            }
        if (!valid) throw InvalidDdayRecurrenceException()
        return if (frequency == RecurrenceFrequency.WEEKLY && interval == null) copy(interval = 1) else this
    }

    fun occursOn(
        anchor: LocalDate,
        candidate: LocalDate,
    ): Boolean {
        if ((startDate != null && candidate < startDate) || (endDate != null && candidate > endDate)) return false
        return when (frequency) {
            RecurrenceFrequency.WEEKLY -> {
                // Monday-based week parity extends backwards as well as forwards from the series date.
                val anchorMonday = anchor.toEpochDay() - anchor.dayOfWeek.value + 1
                val candidateMonday = candidate.toEpochDay() - candidate.dayOfWeek.value + 1
                candidate.dayOfWeek in requireNotNull(weekdays) &&
                    Math.floorMod((candidateMonday - anchorMonday) / 7, requireNotNull(interval).toLong()) == 0L
            }

            RecurrenceFrequency.MONTHLY -> {
                if (dayOfMonth != null) {
                    candidate.dayOfMonth == dayOfMonth
                } else {
                    candidate.dayOfWeek == weekday &&
                        if (ordinal == -1) {
                            candidate.dayOfMonth + 7 > candidate.lengthOfMonth()
                        } else {
                            (candidate.dayOfMonth - 1) / 7 + 1 == ordinal
                        }
                }
            }

            RecurrenceFrequency.YEARLY -> {
                candidate.monthValue == month && candidate.dayOfMonth == dayOfMonth
            }
        }
    }

    override fun toString(): String = "DdayRecurrence([redacted])"
}

// Parse the new rule strictly without changing coercion behavior for existing APIs.
class DdayRecurrenceDeserializer : ValueDeserializer<DdayRecurrence>() {
    override fun deserialize(
        parser: JsonParser,
        ctxt: DeserializationContext,
    ): DdayRecurrence {
        val obj = ctxt.readTree(parser)

        fun invalid(): Nothing = throw DatabindException.from(parser, "recurrence is invalid")
        if (!obj.isObject || obj.propertyNames().any { it !in fields }) invalid()

        fun value(name: String): JsonNode? = obj.get(name)?.takeUnless { it.isNull }

        fun text(node: JsonNode): String = if (node.isString) node.asString() else invalid()

        fun string(name: String): String? = value(name)?.let(::text)

        fun date(name: String): LocalDate? =
            string(name)?.let { value ->
                if (!value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) invalid()
                LocalDate.parse(value)
            }

        fun integer(name: String): Int? =
            value(name)?.let { node ->
                if (!node.isIntegralNumber || !node.canConvertToInt()) invalid()
                node.intValue()
            }
        return try {
            val weekdays =
                value("weekdays")?.let { node ->
                    if (!node.isArray) invalid()
                    (0 until node.size()).map { DayOfWeek.valueOf(text(node.get(it))) }.toSet()
                }
            DdayRecurrence(
                frequency = RecurrenceFrequency.valueOf(string("frequency") ?: invalid()),
                interval = integer("interval"),
                weekdays = weekdays,
                dayOfMonth = integer("dayOfMonth"),
                ordinal = integer("ordinal"),
                weekday = string("weekday")?.let(DayOfWeek::valueOf),
                month = integer("month"),
                startDate = date("startDate"),
                endDate = date("endDate"),
            )
        } catch (_: IllegalArgumentException) {
            invalid()
        } catch (_: DateTimeException) {
            invalid()
        }
    }

    private companion object {
        val fields = setOf("frequency", "interval", "weekdays", "dayOfMonth", "ordinal", "weekday", "month", "startDate", "endDate")
    }
}
