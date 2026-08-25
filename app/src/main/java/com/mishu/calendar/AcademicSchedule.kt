package com.mishu.calendar

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

internal data class AcademicTerm(
    val firstClassDate: LocalDate,
    val lastClassDate: LocalDate,
    val excludedDates: Set<LocalDate>
)

internal data class TimetableIdentity(val academicYearRoc: Int, val semester: Int)

internal data class WeeklyCourseSlot(
    val title: String,
    val weekday: DayOfWeek,
    val startTime: LocalTime,
    val endTime: LocalTime,
    val location: String,
    val notes: String
)

internal object AcademicCalendarParser {
    private val identityPattern = Regex("""(\d{2,3})[學学]年度第?([12一二])[學学]期.*?[課课]表""")
    private val entryPattern = Regex("""\(([^)]+)\)([^()]*)""")
    private val holidayKeywords = listOf(
        "放假", "補假", "停課", "中秋", "教師節", "國慶日", "光復節", "行憲紀念日",
        "開國紀念日", "和平紀念日", "兒童節", "清明節", "勞動節", "端午節",
        "春節", "除夕", "小年夜", "農曆新年", "校慶慶祝大會暨園遊會補假"
    )

    fun detectTimetableIdentity(text: String): TimetableIdentity? {
        val compact = text.replace(Regex("""\s+"""), "")
        val match = identityPattern.find(compact) ?: return null
        val semester = when (match.groupValues[2]) {
            "1", "一" -> 1
            "2", "二" -> 2
            else -> return null
        }
        return TimetableIdentity(match.groupValues[1].toInt(), semester)
    }

    fun looksLikeTimetable(text: String): Boolean {
        val compact = text.replace(Regex("""\s+"""), "")
        val hasTitle = compact.contains("課表") || compact.contains("课表")
        val hasGrid = (compact.contains("節次") || compact.contains("节次")) &&
            (compact.contains("星期一") || compact.contains("週一") || compact.contains("周一"))
        return hasTitle && hasGrid
    }

    fun parse(texts: List<String>, identity: TimetableIdentity): AcademicTerm? {
        val compact = texts.joinToString("\n") { it.replace(Regex("""\s+"""), "") }
        val marker = "${identity.academicYearRoc}學年度第${identity.semester}學期行事曆"
        val sectionStart = compact.indexOf(marker).takeIf { it >= 0 } ?: return null
        val nextMarker = "${identity.academicYearRoc}學年度第${if (identity.semester == 1) 2 else 1}學期行事曆"
        val nextStart = compact.indexOf(nextMarker, sectionStart + marker.length).takeIf { it >= 0 }
        val section = compact.substring(sectionStart, nextStart ?: compact.length)
        val entries = entryPattern.findAll(section).mapNotNull { match ->
            parseDateRange(match.groupValues[1], identity)?.let { range ->
                CalendarEntry(range, match.groupValues[2])
            }
        }.toList()

        val firstClassDate = entries.firstNotNullOfOrNull { entry ->
            entry.range.start.takeIf {
                entry.description.contains("開學暨註冊截止日") ||
                    entry.description.contains("開學正式上課") ||
                    entry.description.startsWith("開學")
            }
        } ?: return null
        val finalExamStart = entries.firstNotNullOfOrNull { entry ->
            entry.range.start.takeIf { entry.description.contains("期末考試") }
        } ?: return null
        val lastClassDate = finalExamStart.minusDays(1)
        if (lastClassDate.isBefore(firstClassDate)) return null

        val excluded = entries.asSequence()
            .filter { entry -> holidayKeywords.any(entry.description::contains) }
            .flatMap { entry ->
                generateSequence(entry.range.start) { date ->
                    date.plusDays(1).takeIf { !it.isAfter(entry.range.endInclusive) }
                }
            }
            .filter { date -> !date.isBefore(firstClassDate) && !date.isAfter(lastClassDate) }
            .toSet()
        return AcademicTerm(firstClassDate, lastClassDate, excluded)
    }

    fun parseScheduledEvents(events: List<CalendarEvent>): AcademicTerm? {
        val entries = events.map { event ->
            ScheduledCalendarEntry(
                start = event.start.toLocalDate(),
                endInclusive = inclusiveEndDate(event),
                description = "${event.title}\n${event.notes}"
            )
        }
        val firstClassDate = entries.asSequence()
            .filter { entry -> classStartKeywords.any(entry.description::contains) }
            .minOfOrNull(ScheduledCalendarEntry::start)
            ?: return null
        val finalExamStart = entries.asSequence()
            .filter { entry -> finalExamKeywords.any(entry.description::contains) }
            .map(ScheduledCalendarEntry::start)
            .filter { !it.isBefore(firstClassDate) }
            .minOrNull()
            ?: return null
        val lastClassDate = finalExamStart.minusDays(1)
        if (lastClassDate.isBefore(firstClassDate)) return null

        val excluded = entries.asSequence()
            .filter { entry -> holidayKeywords.any(entry.description::contains) }
            .flatMap { entry ->
                generateSequence(entry.start) { date ->
                    date.plusDays(1).takeIf { !it.isAfter(entry.endInclusive) }
                }
            }
            .filter { date -> !date.isBefore(firstClassDate) && !date.isAfter(lastClassDate) }
            .toSet()
        return AcademicTerm(firstClassDate, lastClassDate, excluded)
    }

    private fun inclusiveEndDate(event: CalendarEvent): LocalDate {
        val start = event.start.toLocalDate()
        val rawEnd = event.end.toLocalDate()
        if (!rawEnd.isAfter(start)) return start
        val end = if (event.end.toLocalTime() == LocalTime.MIDNIGHT) rawEnd.minusDays(1) else rawEnd
        return end.coerceAtMost(start.plusDays(MAX_SAVED_EVENT_RANGE_DAYS))
    }

    private fun parseDateRange(value: String, identity: TimetableIdentity): ClosedRange<LocalDate>? {
        val parts = value.split('-', '–', '—').map(String::trim).filter(String::isNotEmpty)
        if (parts.isEmpty()) return null
        val start = parseDate(parts.first(), identity) ?: return null
        val end = if (parts.size == 1) start else parseDate(parts.last(), identity) ?: return null
        return if (end.isBefore(start)) start..start else start..end
    }

    private fun parseDate(value: String, identity: TimetableIdentity): LocalDate? {
        val numbers = value.split('/').mapNotNull(String::toIntOrNull)
        val academicYear = identity.academicYearRoc + 1911
        val (year, month, day) = when (numbers.size) {
            2 -> {
                val month = numbers[0]
                val year = if (identity.semester == 1) {
                    if (month >= 8) academicYear else academicYear + 1
                } else academicYear + 1
                Triple(year, month, numbers[1])
            }
            3 -> Triple(if (numbers[0] < 1000) numbers[0] + 1911 else numbers[0], numbers[1], numbers[2])
            else -> return null
        }
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private data class CalendarEntry(val range: ClosedRange<LocalDate>, val description: String)
    private data class ScheduledCalendarEntry(
        val start: LocalDate,
        val endInclusive: LocalDate,
        val description: String
    )

    private val classStartKeywords = listOf(
        "開學暨註冊截止日", "开学暨注册截止日", "開學正式上課", "开学正式上课", "正式上課", "正式上课"
    )
    private val finalExamKeywords = listOf("期末考試", "期末考试", "期末考")
    private const val MAX_SAVED_EVENT_RANGE_DAYS = 31L
}

internal fun expandWeeklyCourse(
    slot: WeeklyCourseSlot,
    term: AcademicTerm,
    maxOccurrences: Int = 104
): List<CalendarEvent> {
    val firstDate = term.firstClassDate.with(TemporalAdjusters.nextOrSame(slot.weekday))
    if (firstDate.isAfter(term.lastClassDate)) return emptyList()
    return generateSequence(firstDate) { it.plusWeeks(1) }
        .takeWhile { !it.isAfter(term.lastClassDate) }
        .filterNot(term.excludedDates::contains)
        .take(maxOccurrences)
        .map { date ->
            CalendarEvent(
                title = slot.title,
                start = date.atTime(slot.startTime),
                end = date.atTime(slot.endTime),
                location = slot.location,
                notes = slot.notes
            )
        }
        .toList()
}
