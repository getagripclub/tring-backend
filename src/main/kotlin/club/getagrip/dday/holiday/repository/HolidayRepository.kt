package club.getagrip.dday.holiday.repository

import club.getagrip.dday.holiday.domain.KoreanHoliday
import club.getagrip.dday.holiday.domain.SpecialDaySource
import club.getagrip.dday.holiday.domain.deduped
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
        stored.chunked(MERGE_CHUNK).forEach { chunk -> mergeChunk(chunk) }
        deleteStale(year, stored, refreshedSources)
    }

    private fun mergeChunk(holidays: List<KoreanHoliday>) {
        if (holidays.isEmpty()) {
            return
        }
        val values =
            holidays.indices.joinToString(", ") { index ->
                "(:locdate$index, :seq$index, :dateName$index, :isHoliday$index, :dateKind$index, :source$index)"
            }
        var statement =
            jdbc.sql(
                """
                MERGE INTO holiday (locdate, seq, date_name, is_holiday, date_kind, source)
                KEY (locdate, date_name)
                VALUES $values
                """.trimIndent(),
            )
        holidays.forEachIndexed { index, holiday ->
            statement =
                statement
                    .param("locdate$index", holiday.locdate)
                    .param("seq$index", holiday.seq)
                    .param("dateName$index", holiday.dateName)
                    .param("isHoliday$index", holiday.isHoliday)
                    .param("dateKind$index", holiday.dateKind)
                    .param("source$index", holiday.source.kind)
        }
        statement.update()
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
        val (start, end) = locdateRange(year, null)
        val keep = holidays.distinctBy { it.locdate to it.dateName }
        val sql =
            buildString {
                append(
                    """
                    DELETE FROM holiday
                    WHERE locdate BETWEEN :start AND :end
                      AND source IN (:sources)
                    """.trimIndent(),
                )
                if (keep.isNotEmpty()) {
                    append("\nAND NOT (")
                    append(
                        keep.indices.joinToString(" OR ") { index ->
                            "(locdate = :keepLoc$index AND date_name = :keepName$index)"
                        },
                    )
                    append(")")
                }
            }
        var statement =
            jdbc
                .sql(sql)
                .param("start", start)
                .param("end", end)
                .param("sources", refreshedSources.map { it.kind })
        keep.forEachIndexed { index, holiday ->
            statement =
                statement
                    .param("keepLoc$index", holiday.locdate)
                    .param("keepName$index", holiday.dateName)
        }
        statement.update()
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

    private companion object {
        const val MERGE_CHUNK = 100
    }
}
