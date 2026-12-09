package com.alphax.aiubportal.core.offline

import java.time.LocalDate

data class CourseScheduleItem(
    val courseName: String,
    val startMinute: Int,
    val endMinute: Int,
    val room: String = "",
    val href: String = "",
    val timeLabel: String = ""
)

/** In-memory refresh payload for the Home page's asynchronously loaded Registered Courses panel. */
data class HomeSemesterOption(
    val value: String,
    val label: String
)

data class HomeRegistrationRefresh(
    val semesterOptions: List<HomeSemesterOption>,
    val selectedSemesterValue: String,
    val courseListHtml: String
)

data class DatedClassSchedule(
    val epochDay: Long,
    val classes: List<CourseScheduleItem>
)

data class WeeklyClassSchedule(
    /** ISO-8601 weekday: Monday=1 through Sunday=7. */
    val isoDayOfWeek: Int,
    val classes: List<CourseScheduleItem>
)

data class CachedHomePageArchive(
    val studentId: String,
    val savedAtMillis: Long,
    val archiveBytes: ByteArray
)

data class OfflineHomeSnapshot(
    val studentId: String,
    val studentName: String,
    /** Small JPEG encoded as Base64; null when the portal has no profile image. */
    val avatarJpegBase64: String?,
    val lastSyncedAtMillis: Long,
    val weeklySchedule: List<WeeklyClassSchedule>,
    /** Exact dates from the portal's rolling schedule window override the weekly pattern. */
    val datedSchedule: List<DatedClassSchedule>
) {
    fun classesFor(date: LocalDate): List<CourseScheduleItem> {
        val exact = datedSchedule.firstOrNull { it.epochDay == date.toEpochDay() }
        val classes = exact?.classes
            ?: weeklySchedule.firstOrNull { it.isoDayOfWeek == date.dayOfWeek.value }?.classes.orEmpty()
        return classes.sortedWith(compareBy<CourseScheduleItem> { it.startMinute }.thenBy { it.courseName })
    }
}

enum class OfflineLoginPhase {
    IDLE,
    SIGNING_IN,
    RETRY_AVAILABLE,
    LOGIN_AVAILABLE,
    SUCCESS
}

data class OfflineLoginUiState(
    val phase: OfflineLoginPhase = OfflineLoginPhase.IDLE,
    val retriesUsed: Int = 0,
    val message: String? = null
)

object OfflineLoginRetryPolicy {
    const val MAX_RETRIES_AFTER_INITIAL_ATTEMPT = 2
    const val MAX_AUTOMATIC_ATTEMPTS = MAX_RETRIES_AFTER_INITIAL_ATTEMPT + 1

    fun phaseAfterFailure(retriesUsed: Int): OfflineLoginPhase =
        if (retriesUsed >= MAX_RETRIES_AFTER_INITIAL_ATTEMPT) OfflineLoginPhase.LOGIN_AVAILABLE
        else OfflineLoginPhase.RETRY_AVAILABLE

    fun canRetry(retriesUsed: Int): Boolean = retriesUsed < MAX_RETRIES_AFTER_INITIAL_ATTEMPT

    /** Bounded delay so each silent authentication attempt is time-limited and predictable. */
    fun delayBeforeRetryMillis(retryNumber: Int): Long =
        retryNumber.coerceIn(1, MAX_RETRIES_AFTER_INITIAL_ATTEMPT) * 1_000L
}
