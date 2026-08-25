package com.mishu.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class AcademicScheduleTest {
    private val identity = TimetableIdentity(academicYearRoc = 115, semester = 1)

    @Test
    fun recognizesTimetableTextWithChineseOrArabicSemesterNumber() {
        val traditional = "節次 時間 星期一 星期二 國立臺北科技大學 115學年度第1學期課表"
        val simplified = "节次 时间 星期一 星期二 115学年度第二学期课表"

        assertTrue(AcademicCalendarParser.looksLikeTimetable(traditional))
        assertTrue(AcademicCalendarParser.looksLikeTimetable(simplified))
        assertEquals(TimetableIdentity(115, 1), AcademicCalendarParser.detectTimetableIdentity(traditional))
        assertEquals(TimetableIdentity(115, 2), AcademicCalendarParser.detectTimetableIdentity(simplified))
    }

    @Test
    fun parsesTermAndHolidayDatesFromAcademicCalendarText() {
        val text = """
            國立臺北科技大學 115 學年度第 1 學期行事曆
            (9/7)開學暨註冊截止日、開學典禮
            (9/25)中秋假
            (9/28)教師節
            (10/9)國慶日補假
            (10/26)光復節補假
            (11/9)校慶慶祝大會暨園遊會補假
            (12/18-12/24)期末考試
            國立臺北科技大學 115 學年度第 2 學期行事曆
        """.trimIndent()

        val term = requireNotNull(AcademicCalendarParser.parse(listOf(text), identity))

        assertEquals(LocalDate.of(2026, 9, 7), term.firstClassDate)
        assertEquals(LocalDate.of(2026, 12, 17), term.lastClassDate)
        assertEquals(
            setOf(
                LocalDate.of(2026, 9, 25),
                LocalDate.of(2026, 9, 28),
                LocalDate.of(2026, 10, 9),
                LocalDate.of(2026, 10, 26),
                LocalDate.of(2026, 11, 9)
            ),
            term.excludedDates
        )
    }

    @Test
    fun rebuildsTermFromAlreadySavedCalendarEvents() {
        val saved = listOf(
            event("開學暨註冊截止日", "2026-09-07T09:00:00"),
            event("中秋假", "2026-09-25T00:00:00"),
            event("國慶日補假", "2026-10-09T00:00:00"),
            event("期末考試", "2026-12-18T09:00:00")
        )

        val term = requireNotNull(AcademicCalendarParser.parseScheduledEvents(saved))

        assertEquals(LocalDate.of(2026, 9, 7), term.firstClassDate)
        assertEquals(LocalDate.of(2026, 12, 17), term.lastClassDate)
        assertEquals(setOf(LocalDate.of(2026, 9, 25), LocalDate.of(2026, 10, 9)), term.excludedDates)
    }

    @Test
    fun expandsKnownWeeklyTimetableToEveryActualClassDay() {
        val excluded = setOf(
            LocalDate.of(2026, 9, 25),
            LocalDate.of(2026, 9, 28),
            LocalDate.of(2026, 10, 9),
            LocalDate.of(2026, 10, 26),
            LocalDate.of(2026, 11, 9)
        )
        val term = AcademicTerm(
            firstClassDate = LocalDate.of(2026, 9, 7),
            lastClassDate = LocalDate.of(2026, 12, 17),
            excludedDates = excluded
        )
        val weekdayCounts = mapOf(
            DayOfWeek.MONDAY to 3,
            DayOfWeek.TUESDAY to 3,
            DayOfWeek.WEDNESDAY to 1,
            DayOfWeek.THURSDAY to 4,
            DayOfWeek.FRIDAY to 4
        )
        val slots = weekdayCounts.flatMap { (weekday, count) ->
            List(count) { index ->
                WeeklyCourseSlot(
                    title = "$weekday-$index",
                    weekday = weekday,
                    startTime = LocalTime.of(8 + index, 10),
                    endTime = LocalTime.of(9 + index, 0),
                    location = "",
                    notes = ""
                )
            }
        }

        val events = slots.flatMap { expandWeeklyCourse(it, term) }

        assertEquals(204, events.size)
        assertEquals(LocalDate.of(2026, 9, 7), events.minOf { it.start.toLocalDate() })
        assertEquals(LocalDate.of(2026, 12, 17), events.maxOf { it.start.toLocalDate() })
        assertTrue(events.none { it.start.toLocalDate() in excluded })
    }

    private fun event(title: String, start: String): CalendarEvent {
        val startTime = LocalDateTime.parse(start)
        return CalendarEvent(
            title = title,
            start = startTime,
            end = startTime.plusHours(1),
            location = "",
            notes = ""
        )
    }
}
