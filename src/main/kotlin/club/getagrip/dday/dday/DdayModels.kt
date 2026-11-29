package club.getagrip.dday.dday

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.reflect.KClass

const val DDAY_NAME_MAX = 100

data class DdayWriteRequest(
    @field:DdayName
    val name: String? = null,
    @field:NotNull(message = "is required")
    val date: LocalDate? = null,
)

data class DdayResponse(
    val id: UUID,
    val name: String,
    val date: LocalDate,
    val createdAt: Instant,
    val updatedAt: Instant,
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
