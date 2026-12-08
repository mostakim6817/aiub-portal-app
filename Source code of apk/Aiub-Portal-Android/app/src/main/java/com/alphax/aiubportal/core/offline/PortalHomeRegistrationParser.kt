package com.alphax.aiubportal.core.offline

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

/** Parses the Home page's semester selector and the partial HTML returned for its selected semester. */
class PortalHomeRegistrationParser {

    fun parseHome(document: Document): HomeRegistrationRequest {
        val select = document.selectFirst("#SemesterDropDown")
            ?: throw IllegalArgumentException("The authenticated Home page did not contain the semester selector")
        val options = select.select("option[value]").mapNotNull { option ->
            val value = option.attr("value").trim()
            val label = option.text().replace(Regex("\\s+"), " ").trim()
            if (value.isEmpty() || label.isEmpty()) null else HomeSemesterOption(value, label)
        }
        require(options.isNotEmpty()) { "The Home page did not list any registration semesters" }

        val selectedOption = select.selectFirst("option[selected][value]")
            ?: select.selectFirst("option[value]")
            ?: throw IllegalArgumentException("The Home page did not select a registration semester")
        val selectedValue = selectedOption.attr("value").trim()
        require(selectedValue.isNotEmpty()) { "The selected registration semester has no course-list URL" }

        return HomeRegistrationRequest(options, selectedValue)
    }

    fun parseCourseList(html: String, request: HomeRegistrationRequest): HomeRegistrationRefresh {
        val document = Jsoup.parseBodyFragment(html)
        val body = document.body()
        val content = body.html().trim()
        val visibleText = body.text().replace(Regex("\\s+"), " ").trim()
        require(content.isNotEmpty()) { "The selected semester did not return any registered-course content" }
        require(!visibleText.equals("loading", ignoreCase = true)) {
            "The selected semester course list is still loading"
        }

        val hasCourseCards = body.selectFirst(".StudentCourseList .panel.panel-primary") != null
        val normalizedText = visibleText.lowercase(Locale.ROOT)
        val hasEmptyState = listOf("no registered course", "no course", "no record", "not registered")
            .any(normalizedText::contains)
        require(hasCourseCards || hasEmptyState) {
            "The selected semester response did not contain a registered-course list"
        }
        require(content.toByteArray(Charsets.UTF_8).size <= MAX_COURSE_LIST_BYTES) {
            "The registered-course list is unexpectedly large"
        }

        return HomeRegistrationRefresh(
            semesterOptions = request.semesterOptions,
            selectedSemesterValue = request.selectedSemesterValue,
            courseListHtml = content
        )
    }

    companion object {
        const val MAX_COURSE_LIST_BYTES = 512 * 1024
    }
}

data class HomeRegistrationRequest(
    val semesterOptions: List<HomeSemesterOption>,
    val selectedSemesterValue: String
)
