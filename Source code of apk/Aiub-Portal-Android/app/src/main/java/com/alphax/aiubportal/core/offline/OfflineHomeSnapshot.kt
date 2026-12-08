package com.alphax.aiubportal.core.offline

import java.time.LocalDate

data class CourseScheduleItem(
    val courseName: String,
    val startMinute: Int,
    val endMinute: Int,
    val room: String = ""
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
    val manualRetriesUsed: Int = 0,
    val message: String? = null
)

object OfflineLoginRetryPolicy {
    const val MAX_MANUAL_RETRIES = 2

    fun phaseAfterFailure(manualRetriesUsed: Int): OfflineLoginPhase =
        if (manualRetriesUsed >= MAX_MANUAL_RETRIES) OfflineLoginPhase.LOGIN_AVAILABLE
        else OfflineLoginPhase.RETRY_AVAILABLE

    fun canRetry(manualRetriesUsed: Int): Boolean = manualRetriesUsed < MAX_MANUAL_RETRIES
}
