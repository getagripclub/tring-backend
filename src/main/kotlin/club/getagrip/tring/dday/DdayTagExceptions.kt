package club.getagrip.tring.dday

import club.getagrip.tring.error.ApiException
import org.springframework.http.HttpStatus

internal class InvalidDdayTagNameException :
    ApiException(HttpStatus.BAD_REQUEST, "name must contain 1 to 40 valid characters", "INVALID_DDAY_TAG_NAME")

internal class InvalidDdayTagColorException :
    ApiException(HttpStatus.BAD_REQUEST, "color must be a six-digit RGB hex value", "INVALID_DDAY_TAG_COLOR")

internal class EmptyDdayTagPatchException : ApiException(HttpStatus.BAD_REQUEST, "name or color is required", "EMPTY_DDAY_TAG_PATCH")

internal class DdayTagNotFoundException : ApiException(HttpStatus.NOT_FOUND, "Tag was not found", "DDAY_TAG_NOT_FOUND")

internal class DuplicateDdayTagNameException :
    ApiException(HttpStatus.CONFLICT, "A tag with this name already exists", "DUPLICATE_DDAY_TAG_NAME")

internal class InvalidDdayTagAssignmentException :
    ApiException(HttpStatus.BAD_REQUEST, "tagIds must contain up to 10 valid IDs", "INVALID_DDAY_TAG_ASSIGNMENT")
