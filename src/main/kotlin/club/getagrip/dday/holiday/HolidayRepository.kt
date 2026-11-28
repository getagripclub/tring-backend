package club.getagrip.dday.holiday

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

interface HolidayRepository {
    fun replaceYear(year: Int, holidays: List<KoreanHoliday>)
    fun find(year: Int, month: Int?): List<KoreanHoliday>
}

@Repository
class JdbcHolidayRepository(
    private val jdbc: JdbcClient,
) : HolidayRepository {
    @Transactional
    override fun replaceYear(year: Int, holidays: List<KoreanHoliday>) {
        holidays.forEach { holiday ->
            jdbc.sql(
                """
                MERGE INTO holiday (locdate, seq, date_name, is_holiday, date_kind)
                KEY (locdate, seq)
                VALUES (:locdate, :seq, :dateName, :isHoliday, :dateKind)
                """.trimIndent(),
            )
                .param("locdate", holiday.locdate)
                .param("seq", holiday.seq)
                .param("dateName", holiday.dateName)
                .param("isHoliday", holiday.isHoliday)
                .param("dateKind", holiday.dateKind)
                .update()
        }
        deleteStale(year, holidays)
    }

    override fun find(year: Int, month: Int?): List<KoreanHoliday> {
        val (start, end) = locdateRange(year, month)
        return jdbc.sql(
            """
            SELECT locdate, seq, date_name, is_holiday, date_kind
            FROM holiday
            WHERE locdate BETWEEN :start AND :end
            ORDER BY locdate, seq
            """.trimIndent(),
        )
            .param("start", start)
            .param("end", end)
            .query { rs, _ ->
                KoreanHoliday(
                    locdate = rs.getInt("locdate"),
                    seq = rs.getInt("seq"),
                    dateName = rs.getString("date_name"),
                    isHoliday = rs.getBoolean("is_holiday"),
                    dateKind = rs.getString("date_kind"),
                )
            }
            .list()
    }

    private fun deleteStale(year: Int, holidays: List<KoreanHoliday>) {
        val (start, end) = locdateRange(year, null)
        val keep = holidays.map { it.locdate to it.seq }.toSet()
        val existing = jdbc.sql(
            """
            SELECT locdate, seq
            FROM holiday
            WHERE locdate BETWEEN :start AND :end
            """.trimIndent(),
        )
            .param("start", start)
            .param("end", end)
            .query { rs, _ -> rs.getInt("locdate") to rs.getInt("seq") }
            .list()
        existing.filter { it !in keep }.forEach { (locdate, seq) ->
            jdbc.sql("DELETE FROM holiday WHERE locdate = :locdate AND seq = :seq")
                .param("locdate", locdate)
                .param("seq", seq)
                .update()
        }
    }

    private fun locdateRange(year: Int, month: Int?): Pair<Int, Int> {
        if (month == null) {
            return (year * 10000 + 101) to (year * 10000 + 1231)
        }
        val prefix = year * 10000 + month * 100
        return (prefix + 1) to (prefix + 31)
    }
}
