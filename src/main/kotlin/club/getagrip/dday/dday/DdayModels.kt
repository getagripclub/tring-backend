package club.getagrip.dday.dday

import com.fasterxml.jackson.annotation.JsonInclude
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.constraints.NotNull
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.reflect.KClass

const val DDAY_NAME_MAX = 100

data class DdayWriteRequest(
    @field:DdayName
    val name: String? = null,
    @field:NotNull(message = "is required")
    val date: LocalDate? = null,
    val startDate: LocalDate? = null,
    val clearStartDate: Boolean = false,
    val repeat: DdayRepeat? = null,
    val hidden: Boolean? = null,
)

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
    val startDate: LocalDate? = null,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val repeat: DdayRepeat? = null,
    val hidden: Boolean = false,
)

internal fun StoredDday.toApiResponse(calendar: Clock): DdayResponse {
    val today = LocalDate.now(calendar)
    return DdayResponse(
        id = id,
        name = name,
        date = date,
        days = ChronoUnit.DAYS.between(today, date),
        createdAt = createdAt,
        updatedAt = updatedAt,
        startDate = startDate,
        repeat = repeat.takeUnless { it == DdayRepeat.NONE },
        hidden = hidden,
    )
}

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
        val message = ddayNameError(value) ?: return true
        context.disableDefaultConstraintViolation()
        context.buildConstraintViolationWithTemplate(message).addConstraintViolation()
        return false
    }
}

internal fun ddayNameError(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    return when {
        trimmed.isEmpty() -> "is required"
        trimmed.length > DDAY_NAME_MAX -> "must be at most $DDAY_NAME_MAX characters"
        else -> null
    }
}
