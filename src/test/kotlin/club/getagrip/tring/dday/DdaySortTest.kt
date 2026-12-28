package club.getagrip.tring.dday

import club.getagrip.tring.error.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

class DdaySortTest {
    @Test
    fun `order by is built only from whitelisted columns and ties on id`() {
        assertThat(ddayOrderBy(emptyList())).isEqualTo("target_date ASC, id ASC")
        assertThat(
            ddayOrderBy(
                listOf(
                    DdayOrder(DdaySortField.DATE, SortDirection.DESC),
                    DdayOrder(DdaySortField.CREATED_AT, SortDirection.DESC),
                    DdayOrder(DdaySortField.UPDATED_AT, SortDirection.ASC),
                ),
            ),
        ).isEqualTo("target_date DESC, created_at DESC, updated_at ASC, id ASC")
        assertThatThrownBy { ddayOrderBy(listOf(DdayOrder(DdaySortField.NAME, SortDirection.ASC))) }
            .isInstanceOf(IllegalStateException::class.java)
        assertThat(requirePageSize(DDAY_PAGE_SIZE_DEFAULT)).isEqualTo(20)
        assertThat(requirePageSize(DDAY_PAGE_SIZE_MAX)).isEqualTo(100)
        assertThat(requirePageSize(101)).isEqualTo(100)
        assertThat(requirePage(0)).isEqualTo(0)
    }

    @Test
    fun `parser accepts each field and direction and rejects the rest`() {
        assertThat(parseDdaySort(null)).containsExactly(DdayOrder(DdaySortField.DATE, SortDirection.ASC))
        assertThat(parseDdaySort(emptyList())).containsExactly(DdayOrder(DdaySortField.DATE, SortDirection.ASC))
        assertThat(parseDdaySort(listOf("date"))).containsExactly(DdayOrder(DdaySortField.DATE, SortDirection.ASC))
        assertThat(parseDdaySort(listOf("name,desc"))).containsExactly(DdayOrder(DdaySortField.NAME, SortDirection.DESC))
        assertThat(parseDdaySort(listOf("createdAt,ASC"))).containsExactly(
            DdayOrder(DdaySortField.CREATED_AT, SortDirection.ASC),
        )
        assertThat(parseDdaySort(listOf("updatedAt,DeSc", "date,asc"))).containsExactly(
            DdayOrder(DdaySortField.UPDATED_AT, SortDirection.DESC),
            DdayOrder(DdaySortField.DATE, SortDirection.ASC),
        )

        assertBad(listOf("userId,asc"), "sort field is not allowed", UnsupportedSortFieldException::class.java, "UNSUPPORTED_SORT_FIELD")
        assertBad(listOf("id,asc"), "sort field is not allowed", UnsupportedSortFieldException::class.java, "UNSUPPORTED_SORT_FIELD")
        assertBad(
            listOf("target_date,asc"),
            "sort field is not allowed",
            UnsupportedSortFieldException::class.java,
            "UNSUPPORTED_SORT_FIELD",
        )
        assertBad(listOf("date,sideways"), "sort direction is invalid", InvalidSortDirectionException::class.java, "INVALID_SORT_DIRECTION")
        assertBad(listOf("date,asc,extra"), "sort is invalid", InvalidSortFormatException::class.java, "INVALID_SORT_FORMAT")
        assertBad(listOf(""), "sort is invalid", InvalidSortFormatException::class.java, "INVALID_SORT_FORMAT")
        assertBad(
            listOf("name,asc", "name,desc"),
            "sort field name is duplicated",
            DuplicateSortFieldException::class.java,
            "DUPLICATE_SORT_FIELD",
        )
        assertBadPage { requirePage(-1) }
        assertBadSize { requirePageSize(0) }
        assertBadSize { requirePageSize(-5) }
    }

    private fun assertBad(
        raw: List<String>,
        message: String,
        type: Class<out ApiException>,
        code: String,
    ) {
        val failure = catchThrowable { parseDdaySort(raw) }
        assertThat(failure).isExactlyInstanceOf(type).hasMessage(message)
        val error = failure as ApiException
        assertThat(error.status).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(error.code).isEqualTo(code)
    }

    private fun assertBadPage(call: () -> Int) {
        assertThatThrownBy { call() }
            .isExactlyInstanceOf(InvalidPageException::class.java)
            .hasMessage("page must be zero or greater")
    }

    private fun assertBadSize(call: () -> Int) {
        assertThatThrownBy { call() }
            .isExactlyInstanceOf(InvalidPageSizeException::class.java)
            .hasMessage("size must be at least 1")
    }
}
