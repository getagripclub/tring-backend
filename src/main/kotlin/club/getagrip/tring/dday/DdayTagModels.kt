package club.getagrip.tring.dday

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonSetter
import io.swagger.v3.oas.annotations.media.Schema
import java.util.UUID

data class DdayTagResponse(
    val id: UUID,
    val name: String,
    @field:Schema(example = "#1A2B3C")
    val color: String,
) {
    override fun toString(): String = "DdayTagResponse([redacted])"
}

data class DdayTagCreateRequest(
    @field:Schema(minLength = 1, maxLength = 40, requiredMode = Schema.RequiredMode.REQUIRED)
    val name: String? = null,
    @field:Schema(example = "#1A2B3C", pattern = "#[0-9A-Fa-f]{6}", requiredMode = Schema.RequiredMode.REQUIRED)
    val color: String? = null,
) {
    override fun toString(): String = "DdayTagCreateRequest([redacted])"
}

class DdayTagPatchRequest {
    @get:JsonIgnore
    var nameSpecified: Boolean = false
        private set

    @set:JsonSetter("name")
    var name: String? = null
        set(value) {
            field = value
            nameSpecified = true
        }

    @get:JsonIgnore
    var colorSpecified: Boolean = false
        private set

    @set:JsonSetter("color")
    var color: String? = null
        set(value) {
            field = value
            colorSpecified = true
        }

    override fun toString(): String = "DdayTagPatchRequest([redacted])"
}

data class DdayTagAssignmentRequest(
    val tagIds: List<UUID?>? = null,
)
