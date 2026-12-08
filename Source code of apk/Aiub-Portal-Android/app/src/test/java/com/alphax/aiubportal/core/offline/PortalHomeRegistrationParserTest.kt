package com.alphax.aiubportal.core.offline

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PortalHomeRegistrationParserTest {

    private val parser = PortalHomeRegistrationParser()

    @Test
    fun readsCurrentSemesterAndCourseFragmentForBackgroundRefresh() {
        val request = parser.parseHome(
            Jsoup.parse(
                """
                    <select id="SemesterDropDown">
                      <option value="/Student/Home/CourseList?semester=old">2025-2026, Summer</option>
                      <option value="/Student/Home/CourseList?semester=current" selected="selected">2026-2027, Fall</option>
                    </select>
                """.trimIndent()
            )
        )

        val refresh = parser.parseCourseList(
            """
                <div class="StudentCourseList">
                  <div class="panel panel-primary">
                    <div class="panel-body">CSE 1111 - Programming [A]</div>
                  </div>
                </div>
            """.trimIndent(),
            request
        )

        assertEquals("/Student/Home/CourseList?semester=current", refresh.selectedSemesterValue)
        assertEquals("2026-2027, Fall", refresh.semesterOptions.last().label)
        assertEquals(2, refresh.semesterOptions.size)
        org.junit.Assert.assertTrue(refresh.courseListHtml.contains("CSE 1111"))
    }

    @Test
    fun acceptsAValidEmptyRegistrationSemester() {
        val request = HomeRegistrationRequest(
            semesterOptions = listOf(HomeSemesterOption("/Student/Home/CourseList", "Current")),
            selectedSemesterValue = "/Student/Home/CourseList"
        )

        val refresh = parser.parseCourseList(
            "<div class=\"empty\">No registered courses found.</div>", request
        )

        assertEquals("No registered courses found.", Jsoup.parseBodyFragment(refresh.courseListHtml).text())
        assertEquals("/Student/Home/CourseList", refresh.selectedSemesterValue)
    }

    @Test
    fun rejectsAnUnfinishedOrUnrelatedCourseFragment() {
        val request = HomeRegistrationRequest(
            semesterOptions = listOf(HomeSemesterOption("/Student/Home/CourseList", "Current")),
            selectedSemesterValue = "/Student/Home/CourseList"
        )

        assertThrows(IllegalArgumentException::class.java) {
            parser.parseCourseList("<div>Loading...</div>", request)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parser.parseCourseList("<div>Unexpected content</div>", request)
        }
    }
}
