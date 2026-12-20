package com.localalbum.analysis

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.time.DateTimeException

/** 以手机本地日历日比较，不用 24 小时推算。日期区间包含首尾两天。 */
data class DateRange(val start: LocalDate, val end: LocalDate = start) {
    init { require(!end.isBefore(start)) }
    fun contains(day: LocalDate) = !day.isBefore(start) && !day.isAfter(end)
    companion object {
        /** 自然周以本地周一开始，周日结束，不等同于向前滚动的七天。 */
        fun weekOf(day: LocalDate): DateRange {
            val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            return DateRange(monday, monday.plusDays(6))
        }

        private val compact = Regex("""(\d{4})(\d{2})(\d{2})""")
        private val separated = Regex("""(\d{4})([-./])(\d{1,2})\2(\d{1,2})""")
        private val chinese = Regex("""(\d{4})年(\d{1,2})月(\d{1,2})日?""")
        fun parse(raw: String): LocalDate? {
            val text = raw.trim()
            val parts = compact.matchEntire(text)?.groupValues ?: chinese.matchEntire(text)?.groupValues
                ?: separated.matchEntire(text)?.groupValues?.let { listOf(it[0], it[1], it[3], it[4]) }
                ?: return null
            return try {
                LocalDate.of(parts[1].toInt(), parts[2].toInt(), parts[3].toInt()).takeIf { it.year > 0 }
            } catch (_: DateTimeException) { null }
        }
    }
}
