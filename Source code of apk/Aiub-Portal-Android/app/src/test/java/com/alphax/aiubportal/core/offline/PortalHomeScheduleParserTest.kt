package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PortalHomeScheduleParserTest {

    private val parser = PortalHomeScheduleParser()

    @Test
    fun parsesTodayTomorrowAndDatedRowsIntoDeviceDates() {
        val snapshot = parser.parse(
            html = scheduleHtml,
            studentId = "student-1",
            fallbackName = "Cached Student",
            today = LocalDate.of(2026, 11, 29), // Sunday
            syncedAtMillis = 123L
        )

        assertEquals("Cached Student", snapshot.studentName)
        assertEquals(123L, snapshot.lastSyncedAtMillis)
        assertEquals("OOAD [K]", snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().courseName)
        assertEquals(9 * 60 + 40, snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().startMinute)
        assertEquals(11 * 60 + 10, snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().endMinute)
        assertEquals("3111", snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().room)
        assertEquals("/Student/Section", snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().href)
        assertEquals("Sun 9:40 - Sun 11:10", snapshot.classesFor(LocalDate.of(2026, 11, 29)).single().timeLabel)
        assertEquals("OOP 2 [J]", snapshot.classesFor(LocalDate.of(2026, 11, 30)).single().courseName)
        assertTrue(snapshot.classesFor(LocalDate.of(2026, 12, 1)).isEmpty())
    }

    @Test
    fun nextDateUsesItsOwnWeekdayAfterMidnightAndKeepsPastClassesForThatDay() {
        val snapshot = parser.parse(
            html = scheduleHtml,
            studentId = "student-1",
            today = LocalDate.of(2026, 11, 29),
            syncedAtMillis = 123L
        )

        // The schedule is keyed by date/weekday, not by a frozen "Today" label or the last sync time.
        val atElevenFiftyNine = snapshot.classesFor(LocalDate.of(2026, 11, 29))
        val justAfterMidnight = snapshot.classesFor(LocalDate.of(2026, 11, 30))
        assertEquals("OOAD [K]", atElevenFiftyNine.single().courseName)
        assertEquals("OOP 2 [J]", justAfterMidnight.single().courseName)
        // If the app stays offline beyond the dated rows, the weekly pattern remains available.
        assertEquals("OOP 2 [J]", snapshot.classesFor(LocalDate.of(2026, 12, 7)).single().courseName)
    }

    @Test
    fun infersMissingAmPmFromThePortalClassTimeConvention() {
        val html = """
            <div class="scheduleTable">
              <div class="row">
                <div class="col-md-2"><label>Today</label></div>
                <div class="col-md-10">
                  <div class="col-md-6">
                    <a>Business Communication [I]</a>
                    <div>Time: <label>Sun 11:20 - Sun 12:50 PM</label> Room: <label>DS0803</label></div>
                  </div>
                </div>
              </div>
            </div>
        """.trimIndent()

        val snapshot = parser.parse(
            html, "student-1", today = LocalDate.of(2026, 11, 29), syncedAtMillis = 1L
        )
        val meeting = snapshot.classesFor(LocalDate.of(2026, 11, 29)).single()
        assertEquals(11 * 60 + 20, meeting.startMinute)
        assertEquals(12 * 60 + 50, meeting.endMinute)
    }

    @Test
    fun refusesToCacheAResponseThatIsNotTheAuthenticatedHomeSchedule() {
        val error = runCatching {
            parser.parse("<html><body>Login</body></html>", "student-1", today = LocalDate.now(), syncedAtMillis = 1L)
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    private val scheduleHtml = """
        <a class="navbar-link"><small>PORTAL DISPLAY NAME</small></a>
        <div class="scheduleTable container-fluid">
          <div class="row">
            <div class="col-md-2"><label>Today</label></div>
            <div class="col-md-10">
              <div class="col-md-6">
                <a href="/Student/Section">OOAD [K]</a>
                <div>Time: <label>Sun 9:40 - Sun 11:10</label> Room: <label>3111</label></div>
              </div>
            </div>
          </div>
          <div class="row">
            <div class="col-md-2"><label>Tomorrow</label></div>
            <div class="col-md-10">
              <div class="col-md-6">
                <a href="/Student/Section">OOP 2 [J]</a>
                <div>Time: <label>Mon 3:0 PM - Mon 5:20 PM</label> Room: <label>DS0204</label></div>
              </div>
            </div>
          </div>
          <div class="row">
            <div class="col-md-2"><label for="">1-Dec-2026</label></div>
            <div class="col-md-10"><div class="col-md-12">No Class On This Day</div></div>
          </div>
        </div>
    """.trimIndent()
}
