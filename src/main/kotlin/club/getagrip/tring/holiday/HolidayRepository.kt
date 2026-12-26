package club.getagrip.tring.holiday

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet

interface HolidayRepository {
    fun replaceYear(
        year: Int,
        holidays: List<KoreanHoliday>,
        refreshedSources: Set<SpecialDaySource>,
    )

    fun find(
        year: Int,
        month: Int?,
    ): List<KoreanHoliday>

    fun findAll(
        year: Int,
        month: Int?,
    ): List<KoreanHoliday>
}

internal fun HolidayRepository.replaceYear(
    year: Int,
    holidays: List<KoreanHoliday>,
) {
    replaceYear(year, holidays, holidays.map { it.source }.toSet())
}

@Repository
class JdbcHolidayRepository(
    private val jdbc: JdbcClient,
) : HolidayRepository {
    @Transactional
    override fun replaceYear(
        year: Int,
        holidays: List<KoreanHoliday>,
        refreshedSources: Set<SpecialDaySource>,
    ) {
        val stored = holidays.deduped()
        stored.forEach { holiday ->
            jdbc
                .sql(
                    """
                    INSERT INTO holiday (locdate, seq, date_name, is_holiday, date_kind, source)
                    VALUES (:locdate, :seq, :dateName, :isHoliday, :dateKind, :source)
                    ON CONFLICT (locdate, date_name) DO UPDATE SET
                        seq = EXCLUDED.seq,
                        is_holiday = EXCLUDED.is_holiday,
                        date_kind = EXCLUDED.date_kind,
                        source = EXCLUDED.source
                    """.trimIndent(),
                ).param("locdate", holiday.locdate)
                .param("seq", holiday.seq)
                .param("dateName", holiday.dateName)
                .param("isHoliday", holiday.isHoliday)
                .param("dateKind", holiday.dateKind)
                .param("source", holiday.source.kind)
                .update()
        }
        deleteStale(year, stored, refreshedSources)
    }

    override fun find(
        year: Int,
        month: Int?,
    ): List<KoreanHoliday> = query(year, month, SpecialDaySource.REST)

    override fun findAll(
        year: Int,
        month: Int?,
    ): List<KoreanHoliday> = query(year, month, source = null)

    private fun query(
        year: Int,
        month: Int?,
        source: SpecialDaySource?,
    ): List<KoreanHoliday> {
        val (start, end) = locdateRange(year, month)
        val sql =
            buildString {
                append(
                    """
                    SELECT locdate, seq, date_name, is_holiday, date_kind, source
                    FROM holiday
                    WHERE locdate BETWEEN :start AND :end
                    """.trimIndent(),
                )
                if (source != null) {
                    append("\nAND source = :source")
                }
                append("\nORDER BY locdate, seq, date_name")
            }
        val statement = jdbc.sql(sql).param("start", start).param("end", end)
        val bound = if (source != null) statement.param("source", source.kind) else statement
        return bound.query { rs, _ -> rs.toHoliday() }.list()
    }

    private fun deleteStale(
        year: Int,
        holidays: List<KoreanHoliday>,
        refreshedSources: Set<SpecialDaySource>,
    ) {
        if (refreshedSources.isEmpty()) {
            return
        }
        val refreshed = refreshedSources.map { it.kind }.toSet()
        val (start, end) = locdateRange(year, null)
        val keep = holidays.map { it.locdate to it.dateName }.toSet()
        val existing =
            jdbc
                .sql(
                    """
                    SELECT locdate, date_name, source
                    FROM holiday
                    WHERE locdate BETWEEN :start AND :end
                    """.trimIndent(),
                ).param("start", start)
                .param("end", end)
                .query { rs, _ ->
                    Triple(rs.getInt("locdate"), rs.getString("date_name"), rs.getString("source"))
                }.list()
        existing
            .filter { (locdate, name, source) ->
                source in refreshed && (locdate to name) !in keep
            }.forEach { (locdate, name, _) ->
                jdbc
                    .sql("DELETE FROM holiday WHERE locdate = :locdate AND date_name = :dateName")
                    .param("locdate", locdate)
                    .param("dateName", name)
                    .update()
            }
    }

    private fun locdateRange(
        year: Int,
        month: Int?,
    ): Pair<Int, Int> {
        if (month == null) {
            return (year * 10000 + 101) to (year * 10000 + 1231)
        }
        val prefix = year * 10000 + month * 100
        return (prefix + 1) to (prefix + 31)
    }

    private fun ResultSet.toHoliday(): KoreanHoliday =
        KoreanHoliday(
            locdate = getInt("locdate"),
            seq = getInt("seq"),
            dateName = getString("date_name"),
            isHoliday = getBoolean("is_holiday"),
            dateKind = getString("date_kind"),
            source = SpecialDaySource.fromStored(getString("source")),
        )
}
