package club.getagrip.tring.dday

import club.getagrip.tring.error.ApiException
import org.springframework.http.HttpStatus

internal class InvalidPageException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "page must be zero or greater",
        "INVALID_PAGE",
    )

internal class InvalidPageSizeException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "size must be at least 1",
        "INVALID_PAGE_SIZE",
    )

internal class InvalidSortFormatException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "sort is invalid",
        "INVALID_SORT_FORMAT",
    )

internal class UnsupportedSortFieldException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "sort field is not allowed",
        "UNSUPPORTED_SORT_FIELD",
    )

internal class DuplicateSortFieldException(
    field: DdaySortField,
) : ApiException(
        HttpStatus.BAD_REQUEST,
        "sort field ${field.apiName} is duplicated",
        "DUPLICATE_SORT_FIELD",
    )

internal class InvalidSortDirectionException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "sort direction is invalid",
        "INVALID_SORT_DIRECTION",
    )

internal class DdayNameSortLimitException :
    ApiException(
        HttpStatus.UNPROCESSABLE_CONTENT,
        "Too many D-Days for name sorting; use date sorting",
        "DDAY_NAME_SORT_LIMIT",
    )

internal class DdayNotFoundException :
    ApiException(
        HttpStatus.NOT_FOUND,
        "D-Day was not found",
        "DDAY_NOT_FOUND",
    )

internal class InvalidDdayNameException(
    violation: DdayNameViolation,
) : ApiException(
        HttpStatus.BAD_REQUEST,
        "name ${violation.message}",
        "INVALID_DDAY_NAME",
    )

internal class DdayDateRequiredException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "date is required",
        "DDAY_DATE_REQUIRED",
    )

internal class InvalidDdayRecurrenceException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "recurrence is invalid",
        "INVALID_DDAY_RECURRENCE",
    )

internal class InvalidDdayVisibilityException :
    ApiException(
        HttpStatus.BAD_REQUEST,
        "visibility must be visible, hidden, or all",
        "INVALID_DDAY_VISIBILITY",
    )
