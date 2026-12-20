package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeSnapshotParserTest {
    @Test
    fun parsesOnlyDisplayFieldsAndSameOriginStudentActions() {
        val html = """
            <html><body>
              <nav>
                <a href="/Student/Course?q=course-key">Courses &amp; Results</a>
                <a href="https://example.com/external">External link</a>
                <a href="/Login/Logout">Log Out</a>
              </nav>
              <div class="navbar-text"><a class="navbar-link" href="/Student/Home/Profile">Student Example</a></div>
              <div id="main-content">
                <div class="panel">
                  <div class="panel-heading"><h5 class="panel-title">Class Schedule</h5></div>
                  <div class="panel-body">
                    <div class="scheduleTable container-fluid">
                      <div class="row">
                        <div class="col-md-2"><label>Today</label></div>
                        <div class="col-md-10">
                          <div class="col-md-6">
                            <a href="/Student/Section?q=section-key">Software Design [A]</a>
                            <div>Time: Mon 9:40 - Mon 11:10 Room: B301</div>
                          </div>
                        </div>
                      </div>
                      <div class="row">
                        <div class="col-md-2"><label>Tomorrow</label></div>
                        <div class="col-md-10"><div class="col-md-12">No Class On This Day</div></div>
                      </div>
                    </div>
                  </div>
                </div>
                <a class="btn" href="/Student/Registration/Start">Go to Registration</a>
                <select id="SemesterDropDown">
                  <option value="/Student/Home/CourseList?q=old">Earlier term</option>
                  <option selected="selected" value="/Student/Home/CourseList?q=current">Current term</option>
                </select>
              </div>
            </body></html>
        """.trimIndent()

        val snapshot = OfflineHomeSnapshotParser.parse(
            html = html,
            studentId = "student-001",
            fetchedAtMillis = 1234L
        )

        assertEquals("student-001", snapshot.studentId)
        assertEquals("Student Example", snapshot.studentName)
        assertEquals(1234L, snapshot.fetchedAtMillis)
        assertEquals("Current term", snapshot.registrationSemester)
        assertTrue(snapshot.actions.any { it.title == "Courses & Results" && it.portalPath == "/Student/Course?q=course-key" })
        assertTrue(snapshot.actions.any { it.title == "Go to Registration" })
        assertFalse(snapshot.actions.any { it.title == "External link" || it.title == "Log Out" })
        assertEquals(2, snapshot.scheduleDays.size)
        assertEquals("Today", snapshot.scheduleDays[0].label)
        assertEquals("Software Design [A]", snapshot.scheduleDays[0].classes.single().title)
        assertEquals("Mon 9:40 - Mon 11:10", snapshot.scheduleDays[0].classes.single().time)
        assertEquals("B301", snapshot.scheduleDays[0].classes.single().room)
        assertEquals("No Class On This Day", snapshot.scheduleDays[1].noClassesText)
    }

    @Test
    fun codecRoundTripsSnapshotAndRejectsNonStudentRoutes() {
        val source = OfflineHomeSnapshot(
            studentId = "student-002",
            studentName = "Taylor Student",
            fetchedAtMillis = 999L,
            actions = listOf(
                OfflineHomeAction("courses", "Courses", "/Student/Course?q=valid"),
                OfflineHomeAction("unsafe", "Unsafe", "https://example.com/page"),
                OfflineHomeAction("traversal", "Traversal", "/Student/../Login"),
                OfflineHomeAction("encoded", "Encoded", "/Student%2f..%2fLogin")
            ),
            scheduleDays = listOf(
                OfflineScheduleDay(
                    label = "Today",
                    classes = listOf(OfflineClassSession("Course", "9:00 AM", "A101", "/Student/Section?q=section"))
                )
            ),
            registrationSemester = "Spring",
            profileAvatarJpegBase64 = "YWJj",
            profileAttributes = listOf("Program" to "Computer Science")
        )

        val decoded = OfflineHomeSnapshotCodec.decode(OfflineHomeSnapshotCodec.encode(source))

        assertNotNull(decoded)
        assertEquals(source.studentId, decoded?.studentId)
        assertEquals(source.studentName, decoded?.studentName)
        assertEquals(source.fetchedAtMillis, decoded?.fetchedAtMillis)
        assertEquals("/Student/Course?q=valid", decoded?.actions?.single()?.portalPath)
        assertEquals("/Student/Section?q=section", decoded?.scheduleDays?.single()?.classes?.single()?.portalPath)
        assertEquals("Spring", decoded?.registrationSemester)
        assertEquals("YWJj", decoded?.profileAvatarJpegBase64)
        assertEquals(listOf("Program" to "Computer Science"), decoded?.profileAttributes)
        assertNull(OfflineHomeSnapshotCodec.decode("not-json".toByteArray()))
    }

    @Test
    fun studentRoutesRejectTraversalAndEncodedSeparators() {
        assertTrue(isSafeStudentPortalPath("/Student/Home/Profile?id=123"))
        assertFalse(isSafeStudentPortalPath("/StudentOld/Home"))
        assertFalse(isSafeStudentPortalPath("/Student/../Login"))
        assertFalse(isSafeStudentPortalPath("/Student%2f..%2fLogin"))
        assertFalse(isSafeStudentPortalPath("/Student/%252e%252e/Login"))
        assertFalse(isSafeStudentPortalPath("/Student\\\\Login"))
    }
}
