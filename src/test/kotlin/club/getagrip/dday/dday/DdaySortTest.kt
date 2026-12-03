package club.getagrip.dday.dday

import club.getagrip.dday.common.error.RequestRejectedException
import club.getagrip.dday.dday.service.DDAY_PAGE_SIZE_DEFAULT
import club.getagrip.dday.dday.service.DDAY_PAGE_SIZE_MAX
import club.getagrip.dday.dday.service.DdayOrder
import club.getagrip.dday.dday.service.DdaySortField
import club.getagrip.dday.dday.service.SortDirection
import club.getagrip.dday.dday.service.ddayOrderBy
import club.getagrip.dday.dday.service.parseDdaySort
import club.getagrip.dday.dday.service.requirePage
import club.getagrip.dday.dday.service.requirePageSize
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
                    DdayOrder(DdaySortField.NAME, SortDirection.ASC),
                    DdayOrder(DdaySortField.CREATED_AT, SortDirection.DESC),
                    DdayOrder(DdaySortField.UPDATED_AT, SortDirection.ASC),
                ),
            ),
        ).isEqualTo("target_date DESC, name ASC, created_at DESC, updated_at ASC, id ASC")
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

        assertBad(listOf("userId,asc"), "sort field userId is not allowed")
        assertBad(listOf("id,asc"), "sort field id is not allowed")
        assertBad(listOf("target_date,asc"), "sort field target_date is not allowed")
        assertBad(listOf("date,sideways"), "sort direction sideways is invalid")
        assertBad(listOf("date,asc,extra"), "sort is invalid")
        assertBad(listOf(""), "sort is invalid")
        assertBad(listOf("name,asc", "name,desc"), "sort field name is duplicated")
        assertBadPage { requirePage(-1) }
        assertBadSize { requirePageSize(0) }
        assertBadSize { requirePageSize(-5) }
    }

    private fun assertBad(
        raw: List<String>,
        message: String,
    ) {
        assertThatThrownBy { parseDdaySort(raw) }
            .isInstanceOf(RequestRejectedException::class.java)
            .hasMessage(message)
            .extracting("status")
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    private fun assertBadPage(call: () -> Int) {
        assertThatThrownBy { call() }
            .isInstanceOf(RequestRejectedException::class.java)
            .hasMessage("page must be zero or greater")
    }

    private fun assertBadSize(call: () -> Int) {
        assertThatThrownBy { call() }
            .isInstanceOf(RequestRejectedException::class.java)
            .hasMessage("size must be at least 1")
    }
}
