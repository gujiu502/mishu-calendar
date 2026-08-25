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
    private const val CALENDAR_DATE_PATTERN =
        """\d{1,3}\s*/\s*\d{1,2}(?:\s*[-–—]\s*(?:\d{1,3}\s*/\s*)?\d{1,2}\s*/\s*\d{1,2})?"""
    private val identityPattern = Regex("""(\d{2,3})[學学]年度第?([12一二])[學学]期.*?[課课]表""")
    private val calendarHeaderPattern = Regex(
        """(\d{2,3})\s*[學学]年度第?\s*([12一二])\s*[學学]期(?:行事[曆历]|行政[曆历])"""
    )
    private val datedCalendarEntryPattern = Regex(
        """(?m)\(($CALENDAR_DATE_PATTERN)\s*\)\s*(.*?)(?=\($CALENDAR_DATE_PATTERN\s*\)\s*|\r?$)"""
    )
    private val calendarDateMarkerWhitespacePattern = Regex("""\(([\d\s/–—-]+)\)""")
    private val calendarDateMarkerMissingOpeningPattern = Regex(
        """(?m)^(\s*)($CALENDAR_DATE_PATTERN)\s*\)"""
    )
    private val entryPattern = Regex("""\(([^)]+)\)([^()]*)""")
    private val explicitNoClassDatePattern = Regex("""(\d{1,2}/\d{1,2})\s*全校停[課课]""")
    private val holidayKeywords = listOf(
        "放假", "補假", "停課", "中秋", "教師節", "國慶日", "光復節", "行憲紀念日",
        "開國紀念日", "和平紀念日", "兒童節", "清明節", "勞動節", "端午節",
        "春節", "除夕", "小年夜", "農曆新年", "校慶慶祝大會暨園遊會補假"
    )

    fun detectTimetableIdentity(text: String): TimetableIdentity? {
        val compact = text.replace(Regex("""\s+"""), "")
        val match = identityPattern.find(compact) ?: return null
        val semester = parseSemester(match.groupValues[2]) ?: return null
        return TimetableIdentity(match.groupValues[1].toInt(), semester)
    }

    fun parseCalendarEvents(texts: List<String>): List<CalendarEvent> {
        val source = texts.joinToString("\n")
        val headers = calendarHeaderPattern.findAll(source).toList()
        return headers.flatMapIndexed { index, header ->
            val semester = parseSemester(header.groupValues[2]) ?: return@flatMapIndexed emptyList()
            val identity = TimetableIdentity(header.groupValues[1].toInt(), semester)
            val sectionStart = header.range.last + 1
            val sectionEnd = headers.getOrNull(index + 1)?.range?.first ?: source.length
            val rawSection = source.substring(sectionStart, sectionEnd)
            val normalizedMarkers = calendarDateMarkerWhitespacePattern.replace(
                rawSection
            ) { marker ->
                "(${marker.groupValues[1].replace(Regex("""\s+"""), "")})"
            }
            val section = calendarDateMarkerMissingOpeningPattern.replace(normalizedMarkers) { marker ->
                val date = marker.groupValues[2].replace(Regex("""\s+"""), "")
                "${marker.groupValues[1]}($date)"
            }
            val primary = datedCalendarEntryPattern.findAll(section).mapNotNull { entry ->
                val range = parseDateRange(entry.groupValues[1], identity) ?: return@mapNotNull null
                val title = entry.groupValues[2].replace(Regex("""\s+"""), " ").trim().trimEnd('、')
                if (title.isBlank()) return@mapNotNull null
                calendarEvent(title, range, identity)
            }.toList()
            val compact = section.replace(Regex("""\s+"""), "")
            val fallback = entryPattern.findAll(compact).mapNotNull { entry ->
                val range = parseDateRange(entry.groupValues[1], identity) ?: return@mapNotNull null
                val title = entry.groupValues[2].trim().trimEnd('、')
                if (title.isBlank()) return@mapNotNull null
                calendarEvent(title, range, identity)
            }.toList()
            val unmatchedPrimary = primary.groupingBy(::calendarRangeKey).eachCount().toMutableMap()
            val missingFallback = fallback.filter { event ->
                val key = calendarRangeKey(event)
                val remaining = unmatchedPrimary[key] ?: 0
                if (remaining > 0) {
                    unmatchedPrimary[key] = remaining - 1
                    false
                } else true
            }
            primary + missingFallback
        }.distinctBy { "${it.start}-${it.end}-${it.title}" }.sortedBy { it.start }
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
            .flatMap { entry -> excludedDates(entry.range, entry.description).asSequence() }
            .filter { date -> !date.isBefore(firstClassDate) && !date.isAfter(lastClassDate) }
            .toSet()
        return AcademicTerm(firstClassDate, lastClassDate, excluded)
    }

    fun parseScheduledEvents(events: List<CalendarEvent>, identity: TimetableIdentity? = null): AcademicTerm? {
        val allEntries = events.map { event ->
            ScheduledCalendarEntry(
                start = event.start.toLocalDate(),
                endInclusive = inclusiveEndDate(event),
                description = "${event.title}\n${event.notes}"
            )
        }
        val window = identity?.let(::termWindow)
        val entries = if (window == null) allEntries else allEntries.filter { entry ->
            !entry.endInclusive.isBefore(window.start) && !entry.start.isAfter(window.endInclusive)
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
            .flatMap { entry -> excludedDates(entry.start..entry.endInclusive, entry.description).asSequence() }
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
        val numbers = value.split('/').map(String::trim).mapNotNull(String::toIntOrNull)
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

    private fun calendarEvent(
        title: String,
        range: ClosedRange<LocalDate>,
        identity: TimetableIdentity
    ) = CalendarEvent(
        title = title,
        start = range.start.atStartOfDay(),
        end = range.endInclusive.plusDays(1).atStartOfDay(),
        notes = "${identity.academicYearRoc}學年度第${identity.semester}學期行事曆"
    )

    private fun calendarRangeKey(event: CalendarEvent) = "${event.start}|${event.end}"

    private fun excludedDates(range: ClosedRange<LocalDate>, description: String): List<LocalDate> {
        val explicit = explicitNoClassDatePattern.findAll(description).mapNotNull { match ->
            val (month, day) = match.groupValues[1].split('/').mapNotNull(String::toIntOrNull)
                .takeIf { it.size == 2 } ?: return@mapNotNull null
            (range.start.year - 1..range.endInclusive.year + 1).asSequence()
                .mapNotNull { year -> runCatching { LocalDate.of(year, month, day) }.getOrNull() }
                .firstOrNull { date -> date >= range.start && date <= range.endInclusive }
        }.toList()
        return explicit.ifEmpty {
            generateSequence(range.start) { date ->
                date.plusDays(1).takeIf { !it.isAfter(range.endInclusive) }
            }.toList()
        }
    }

    private fun termWindow(identity: TimetableIdentity): ClosedRange<LocalDate> {
        val academicYear = identity.academicYearRoc + 1911
        return if (identity.semester == 1) {
            LocalDate.of(academicYear, 7, 1)..LocalDate.of(academicYear + 1, 1, 31)
        } else {
            LocalDate.of(academicYear + 1, 1, 1)..LocalDate.of(academicYear + 1, 7, 31)
        }
    }

    private fun parseSemester(value: String): Int? = when (value) {
        "1", "一" -> 1
        "2", "二" -> 2
        else -> null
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
