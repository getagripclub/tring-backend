package club.getagrip.tring.dday

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonSetter
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.reflect.KClass

const val DDAY_NAME_MAX = 100

data class DdayWriteRequest(
    @field:DdayName
    val name: String? = null,
    @field:NotNull(message = "is required")
    val date: LocalDate? = null,
    val notificationEnabled: Boolean? = null,
) {
    // A missing rule preserves the old value, but an explicitly supplied null removes it.
    @get:JsonIgnore
    var recurrenceSpecified: Boolean = false
        private set

    @set:JsonSetter("recurrence")
    var recurrence: DdayRecurrence? = null
        set(value) {
            field = value
            recurrenceSpecified = true
        }

    @get:JsonIgnore
    var targetTimeSpecified: Boolean = false
        private set

    @set:JsonSetter("targetTime")
    var targetTime: LocalTime? = null
        set(value) {
            field = value
            targetTimeSpecified = true
        }

    override fun toString(): String = "DdayWriteRequest([redacted])"
}

data class DdayResponse(
    val id: UUID,
    val name: String,
    @field:Schema(description = "Korean calendar date, yyyy-MM-dd. Not an instant.", example = "2026-12-25")
    val date: LocalDate,
    @field:Schema(
        description =
            "Calendar days from today in Asia/Seoul until date. " +
                "0 on that date, positive before it, negative after it. The day changes at 00:00 Asia/Seoul.",
        example = "25",
    )
    val days: Long,
    val createdAt: Instant,
    val updatedAt: Instant,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val recurrence: DdayRecurrence? = null,
    val hidden: Boolean = false,
    val notificationEnabled: Boolean = false,
    @field:Schema(description = "Optional schedule local time in Asia/Seoul; enabled notifications use midnight if null.")
    val targetTime: LocalTime? = null,
) {
    override fun toString(): String = "DdayResponse([redacted])"
}

internal fun StoredDday.toApiResponse(
    today: LocalDate,
    plaintextName: String,
): DdayResponse =
    DdayResponse(
        id = id,
        name = plaintextName,
        date = date,
        days = ChronoUnit.DAYS.between(today, date),
        createdAt = createdAt,
        updatedAt = updatedAt,
        recurrence = recurrence,
        hidden = hidden,
        notificationEnabled = notificationEnabled,
        targetTime = targetTime,
    )

data class DdayPageResponse(
    val content: List<DdayResponse>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val totalPages: Int,
    val hasNext: Boolean,
)

@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [DdayNameValidator::class])
annotation class DdayName(
    val message: String = "is invalid",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class DdayNameValidator : ConstraintValidator<DdayName, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean {
        val violation = ddayNameError(value) ?: return true
        context.disableDefaultConstraintViolation()
        context.buildConstraintViolationWithTemplate(violation.message).addConstraintViolation()
        return false
    }
}

internal enum class DdayNameViolation(
    val message: String,
) {
    REQUIRED("is required"),
    TOO_LONG("must be at most $DDAY_NAME_MAX characters"),
    INVALID("is invalid"),
}

internal fun ddayNameError(raw: String?): DdayNameViolation? {
    val trimmed = raw?.trim().orEmpty()
    return when {
        trimmed.isEmpty() -> DdayNameViolation.REQUIRED
        trimmed.length > DDAY_NAME_MAX -> DdayNameViolation.TOO_LONG
        '\u0000' in trimmed || !Charsets.UTF_8.newEncoder().canEncode(trimmed) -> DdayNameViolation.INVALID
        else -> null
    }
}
