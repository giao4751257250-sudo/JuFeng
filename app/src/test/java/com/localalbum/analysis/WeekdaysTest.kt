package com.localalbum.analysis

import com.localalbum.data.Photo
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class WeekdaysTest {
    private fun row(id: Int, instant: Instant) = Photo("content://weekday/$id", "$id.jpg", "DCIM/",
        instant.toEpochMilli(), 42, 2, 123, 200, 300, sha256 = "a".repeat(64),
        tags = "自拍|人像", analyzed = true)

    private val monday = LocalDate.of(2025, 12, 29)
    private val days = DayOfWeek.values().toList()

    @Test fun naturalWeeksIncludeBothEndsAcrossYearAndMonth() {
        val range = DateRange.weekOf(LocalDate.of(2026, 1, 1))
        assertEquals(monday, range.start)
        assertEquals(LocalDate.of(2026, 1, 4), range.end)
        assertEquals(range, DateRange.weekOf(range.start))
        assertEquals(range, DateRange.weekOf(range.end))
        assertEquals(range.start.minusDays(1), DateRange.weekOf(range.start.minusDays(1)).end)
        assertEquals(range.start.plusWeeks(1), DateRange.weekOf(range.end.plusDays(1)).start)
        assertEquals(LocalDate.of(2024, 3, 3), DateRange.weekOf(LocalDate.of(2024, 2, 29)).end)
    }

    @Test fun toggledWeekdaysCanRoundTripOrClear() {
        val sunday = Weekdays.ANY.toggle(DayOfWeek.SUNDAY)
        assertEquals(listOf(DayOfWeek.SUNDAY), days.filter(sunday::matches))
        assertEquals(sunday, Weekdays.restore(sunday.bits))
        assertEquals(Weekdays.WEEKEND, sunday.toggle(DayOfWeek.SATURDAY))
        assertEquals(Weekdays.ANY, sunday.toggle(DayOfWeek.SUNDAY))
        assertEquals(Weekdays.ANY, days.fold(Weekdays.ANY) { selected, day -> selected.toggle(day) }.normalized())
        for (value in listOf(null, -1, 128, 9999)) assertEquals(Weekdays.ANY, Weekdays.restore(value))
    }

    @Test fun allSubsetsPreserveTheSameResultsAsFilteringLocalDatesDirectly() {
        val zone = ZoneId.of("Asia/Shanghai")
        val photos = (0..20).reversed().map { i -> row(i, monday.plusDays(i.toLong()).atStartOfDay(zone).toInstant()) }
        val original = Collections.index(photos, zone)
        val range = DateRange(monday.plusDays(2), monday.plusDays(12))
        for (mask in 0..127) {
            val selected = days.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val set = selected.fold(Weekdays.ANY) { value, day -> value.toggle(day) }
            for (interval in listOf(null, range)) {
                val wanted = photos.filter {
                    val date = Instant.ofEpochMilli(it.takenAt).atZone(zone).toLocalDate()
                    (interval == null || interval.contains(date)) && (selected.isEmpty() || date.dayOfWeek in selected)
                }
                val filtered = original.filtered(interval, false, primaryOnly = true, weekdays = set)
                assertEquals(wanted, filtered.photos)
                assertEquals(wanted, filtered.days.flatMap { it.photos })
                assertEquals(wanted, filtered.topics["自拍"]?.photos.orEmpty())
                assertFalse("人像" in filtered.topics)
                val reversed = original.filtered(interval, true, weekdays = set)
                assertEquals(wanted.reversed(), reversed.photos)
                assertEquals(wanted.reversed(), reversed.topics["人像"]?.photos.orEmpty())
            }
        }
        assertSame(original, original.filtered(null, false, weekdays = Weekdays.ANY))
    }

    @Test fun saturdaySundayAndMondayFollowLocalMidnight() {
        val rows = listOf("2026-03-08T16:00:00Z", "2026-03-08T15:59:59Z", "2026-03-07T16:00:00Z",
            "2026-03-06T16:00:00Z", "2026-03-06T15:59:59Z").mapIndexed { i, text -> row(i, Instant.parse(text)) }
        val index = Collections.index(rows, ZoneId.of("Asia/Shanghai"))
        val weekend = index.filtered(null, false, weekdays = Weekdays.WEEKEND)
        assertEquals(rows.subList(1, 4), weekend.photos)
        assertEquals(listOf(2, 1), weekend.days.map { it.photos.size })
        val sunday = Weekdays.ANY.toggle(DayOfWeek.SUNDAY)
        assertEquals(listOf(rows[2], rows[1]), index.filtered(null, true, weekdays = sunday).photos)
        assertEquals(listOf(rows[0], rows[1]), Collections.index(rows, ZoneOffset.UTC)
            .filtered(null, false, weekdays = sunday).photos)
    }

    @Test fun dstTransitionsUseCalendarWeekdaysInsteadOfFixedHourWindows() {
        val photos = listOf("2024-11-04T05:00:00Z", "2024-11-04T04:59:59Z",
            "2024-11-03T06:10:00Z", "2024-11-03T05:10:00Z", "2024-03-11T04:00:00Z",
            "2024-03-11T03:59:59Z", "2024-03-10T05:00:00Z", "2024-03-10T04:59:59Z")
            .mapIndexed { i, text -> row(i, Instant.parse(text)) }
        val index = Collections.index(photos, ZoneId.of("America/New_York"))
        val matches = index.filtered(null, false, weekdays = Weekdays.ANY.toggle(DayOfWeek.SUNDAY))
        assertEquals(listOf(1, 2, 3, 5, 6).map { photos[it] }, matches.photos)
        assertEquals(listOf(3, 2), matches.days.map { it.photos.size })
    }

    @Test fun noMatchDoesNotBroadenSearchOrChangeTheDuplicateGroup() {
        val rows = listOf(row(0, monday.atStartOfDay(ZoneOffset.UTC).toInstant()),
            row(1, monday.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()))
        val index = Collections.index(rows, ZoneOffset.UTC)
        val none = index.filtered(DateRange(monday), false, weekdays = Weekdays.WEEKEND)
        assertTrue(none.photos.isEmpty() && none.days.isEmpty() && none.topics.isEmpty())
        assertEquals(rows, ExactCopies.preview(index.photos).single().members)
    }
}
