package com.alphax.aiubportal.core.offline

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale

/** Parses the server-rendered Class Schedule block without retaining the authenticated HTML. */
class PortalHomeScheduleParser {

    private val dateFormatter: DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("d-MMM-uuuu")
        .toFormatter(Locale.ENGLISH)

    fun parse(
        html: String,
        studentId: String,
        fallbackName: String = "Student",
        avatarJpegBase64: String? = null,
        today: LocalDate,
        syncedAtMillis: Long
    ): OfflineHomeSnapshot = parseDocument(
        Jsoup.parse(html), studentId, fallbackName, avatarJpegBase64, today, syncedAtMillis
    )

    fun parseDocument(
        document: Document,
        studentId: String,
        fallbackName: String = "Student",
        avatarJpegBase64: String? = null,
        today: LocalDate,
        syncedAtMillis: Long
    ): OfflineHomeSnapshot {
        val table = document.selectFirst(".scheduleTable")
            ?: throw IllegalArgumentException("The authenticated home page did not contain a Class Schedule table")

        val dated = table.children()
            .filter { it.hasClass("row") }
            .mapNotNull { row -> parseDayRow(row, today) }
        if (dated.isEmpty()) {
            throw IllegalArgumentException("No dated rows were found in the Class Schedule table")
        }

        val weekly = dated
            .groupBy { LocalDate.ofEpochDay(it.epochDay).dayOfWeek.value }
            .map { (day, schedules) ->
                WeeklyClassSchedule(
                    isoDayOfWeek = day,
                    classes = schedules.flatMap { it.classes }.distinct().sortedBy { it.startMinute }
                )
            }
            .sortedBy { it.isoDayOfWeek }

        val pageName = document.selectFirst("a.navbar-link small")?.text()?.trim().orEmpty()
        return OfflineHomeSnapshot(
            studentId = studentId.trim(),
            studentName = fallbackName.trim().takeIf { it.isNotEmpty() && it != "Student" }
                ?: pageName.takeIf { it.isNotEmpty() }
                ?: "Student",
            avatarJpegBase64 = avatarJpegBase64,
            lastSyncedAtMillis = syncedAtMillis,
            weeklySchedule = weekly,
            datedSchedule = dated
        )
    }

    private fun parseDayRow(row: Element, today: LocalDate): DatedClassSchedule? {
        val label = row.selectFirst(".col-md-2")?.text()?.trim().orEmpty()
        val date = resolveDate(label, today) ?: return null
        val classColumn = row.selectFirst(".col-md-10")
        val cards = classColumn?.children().orEmpty().filter { it.selectFirst("a") != null }
        val classes = cards.mapNotNull(::parseClassCard).distinct()
        return DatedClassSchedule(date.toEpochDay(), classes)
    }

    private fun resolveDate(label: String, today: LocalDate): LocalDate? {
        when (label.trim().lowercase(Locale.ROOT)) {
            "today" -> return today
            "tomorrow" -> return today.plusDays(1)
        }
        return try {
            LocalDate.parse(label.trim(), dateFormatter)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun parseClassCard(card: Element): CourseScheduleItem? {
        val courseName = card.selectFirst("a")?.text()?.trim().orEmpty()
        if (courseName.isEmpty()) return null

        val cardText = card.text().replace(Regex("\\s+"), " ").trim()
        val timeText = Regex("(?i)\\bTime:\\s*(.+?)(?=\\s+Room:|$)")
            .find(cardText)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val range = parseTimeRange(timeText) ?: return null
        val room = Regex("(?i)\\bRoom:\\s*(.*)$")
            .find(cardText)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        return CourseScheduleItem(
            courseName = courseName,
            startMinute = range.first,
            endMinute = range.second,
            room = room,
            href = card.selectFirst("a")?.attr("href")?.trim().orEmpty(),
            timeLabel = timeText
        )
    }

    private data class ParsedTime(val hour: Int, val minute: Int, val period: String?)

    private val timeRangePattern = Regex(
        """(?i)^\s*(?:(?:sun(?:day)?|mon(?:day)?|tue(?:sday)?|wed(?:nesday)?|thu(?:rsday)?|fri(?:day)?|sat(?:urday)?)\.?\s+)?(\d{1,2})(?::(\d{1,2}))?\s*(AM|PM)?\s*[-–]\s*(?:(?:sun(?:day)?|mon(?:day)?|tue(?:sday)?|wed(?:nesday)?|thu(?:rsday)?|fri(?:day)?|sat(?:urday)?)\.?\s+)?(\d{1,2})(?::(\d{1,2}))?\s*(AM|PM)?\s*$"""
    )

    private fun parseTimeRange(raw: String): Pair<Int, Int>? {
        val match = timeRangePattern.matchEntire(raw) ?: return null
        val start = ParsedTime(
            hour = match.groupValues[1].toIntOrNull() ?: return null,
            minute = match.groupValues[2].toIntOrNull() ?: 0,
            period = match.groupValues[3].uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        )
        val end = ParsedTime(
            hour = match.groupValues[4].toIntOrNull() ?: return null,
            minute = match.groupValues[5].toIntOrNull() ?: 0,
            period = match.groupValues[6].uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        )
        if (start.hour !in 1..12 || end.hour !in 1..12 || start.minute !in 0..59 || end.minute !in 0..59) {
            return null
        }

        var startMinute = toMinuteOfDay(start.hour, start.minute, start.period ?: inferredPeriod(start.hour))
        var endMinute = toMinuteOfDay(end.hour, end.minute, end.period ?: inferredPeriod(end.hour))

        if (start.period == null && end.period != null) {
            val samePeriod = toMinuteOfDay(start.hour, start.minute, end.period)
            val opposite = toMinuteOfDay(start.hour, start.minute, oppositePeriod(end.period))
            startMinute = if (samePeriod < endMinute) samePeriod else opposite
        }
        if (end.period == null && start.period != null) {
            val samePeriod = toMinuteOfDay(end.hour, end.minute, start.period)
            val opposite = toMinuteOfDay(end.hour, end.minute, oppositePeriod(start.period))
            endMinute = if (samePeriod > startMinute) samePeriod else opposite
        }
        if (endMinute <= startMinute) return null
        return startMinute to endMinute
    }

    private fun inferredPeriod(hour: Int): String = when (hour) {
        12 -> "PM"
        in 1..7 -> "PM"
        else -> "AM"
    }

    private fun oppositePeriod(period: String): String = if (period == "AM") "PM" else "AM"

    private fun toMinuteOfDay(hour: Int, minute: Int, period: String): Int {
        val hour24 = when {
            period == "AM" && hour == 12 -> 0
            period == "PM" && hour != 12 -> hour + 12
            else -> hour
        }
        return hour24 * 60 + minute
    }
}
