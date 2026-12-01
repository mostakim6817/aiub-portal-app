package com.alphax.aiubportal.core.registration

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class ValidatedRegistrationHelperConfig(
    val canonicalJson: String,
    val courses: List<RegistrationHelperCourse>
) {
    val courseCount: Int get() = courses.size
}

data class RegistrationHelperValidation(
    val config: ValidatedRegistrationHelperConfig? = null,
    val errorMessage: String? = null
) {
    val isValid: Boolean get() = config != null
}

/** Validates and canonicalizes the small JSON contract shared by the builder and app. */
object RegistrationHelperConfigParser {
    private const val SUPPORTED_VERSION = 1
    private const val MAX_COURSES = 100
    private const val MAX_SECTIONS_PER_COURSE = 50
    private const val MAX_JSON_LENGTH = 100_000

    fun validateAndNormalize(rawJson: String): RegistrationHelperValidation {
        if (rawJson.isBlank()) {
            return RegistrationHelperValidation(errorMessage = "Paste a course list before saving.")
        }
        if (rawJson.length > MAX_JSON_LENGTH) {
            return RegistrationHelperValidation(errorMessage = "The course list is too large to save.")
        }

        return try {
            val root = JSONObject(rawJson)
            val version = root.opt("version")
            if (version !is Number || version.toDouble() != SUPPORTED_VERSION.toDouble()) {
                return RegistrationHelperValidation(errorMessage = "Unsupported JSON version. Please export it again from the builder.")
            }

            val inputCourses = root.optJSONArray("courses")
                ?: return RegistrationHelperValidation(errorMessage = "The JSON must contain a courses array.")
            if (inputCourses.length() == 0) {
                return RegistrationHelperValidation(errorMessage = "Add at least one course before saving.")
            }
            if (inputCourses.length() > MAX_COURSES) {
                return RegistrationHelperValidation(errorMessage = "The course list cannot contain more than $MAX_COURSES courses.")
            }

            val normalizedCourses = JSONArray()
            val parsedCourses = ArrayList<RegistrationHelperCourse>(inputCourses.length())
            val seenCourseNames = HashSet<String>()

            for (courseIndex in 0 until inputCourses.length()) {
                val inputCourse = inputCourses.optJSONObject(courseIndex)
                    ?: return RegistrationHelperValidation(errorMessage = "Course ${courseIndex + 1} must be an object.")

                if (!inputCourse.has("name") || inputCourse.isNull("name") || inputCourse.opt("name") !is String) {
                    return RegistrationHelperValidation(errorMessage = "Course ${courseIndex + 1} needs a name.")
                }
                val name = normalizeCourseName(inputCourse.optString("name"))
                if (name.isBlank()) {
                    return RegistrationHelperValidation(errorMessage = "Course ${courseIndex + 1} needs a name.")
                }
                if (!seenCourseNames.add(name)) {
                    return RegistrationHelperValidation(errorMessage = "The course '$name' appears more than once.")
                }

                val inputSections = inputCourse.optJSONArray("sections")
                    ?: return RegistrationHelperValidation(errorMessage = "Add a sections array for '$name'.")
                if (inputSections.length() == 0) {
                    return RegistrationHelperValidation(errorMessage = "Add at least one section for '$name'.")
                }
                if (inputSections.length() > MAX_SECTIONS_PER_COURSE) {
                    return RegistrationHelperValidation(errorMessage = "'$name' cannot contain more than $MAX_SECTIONS_PER_COURSE preferred sections.")
                }

                val normalizedSections = JSONArray()
                val parsedSections = ArrayList<String>(inputSections.length())
                val seenSections = HashSet<String>()
                for (sectionIndex in 0 until inputSections.length()) {
                    val inputSection = inputSections.opt(sectionIndex)
                    if (inputSection !is String) {
                        return RegistrationHelperValidation(errorMessage = "Section ${sectionIndex + 1} for '$name' must be text.")
                    }
                    val sectionParts = inputSection.split(',', limit = MAX_SECTIONS_PER_COURSE + 1)
                    if (sectionParts.any { it.isBlank() }) {
                        return RegistrationHelperValidation(errorMessage = "Section ${sectionIndex + 1} for '$name' is empty.")
                    }
                    if (parsedSections.size + sectionParts.size > MAX_SECTIONS_PER_COURSE) {
                        return RegistrationHelperValidation(errorMessage = "'$name' cannot contain more than $MAX_SECTIONS_PER_COURSE preferred sections.")
                    }
                    for (sectionPart in sectionParts) {
                        val section = normalizeSection(sectionPart)
                        if (section.isBlank()) {
                            return RegistrationHelperValidation(errorMessage = "Section ${sectionIndex + 1} for '$name' is empty.")
                        }
                        if (!seenSections.add(section)) {
                            return RegistrationHelperValidation(errorMessage = "Section '$section' is duplicated for '$name'.")
                        }
                        normalizedSections.put(section)
                        parsedSections.add(section)
                    }
                }

                normalizedCourses.put(
                    JSONObject()
                        .put("name", name)
                        .put("sections", normalizedSections)
                )
                parsedCourses.add(RegistrationHelperCourse(name, parsedSections))
            }

            val canonical = JSONObject()
                .put("version", SUPPORTED_VERSION)
                .put("courses", normalizedCourses)
                .toString(2)

            RegistrationHelperValidation(
                config = ValidatedRegistrationHelperConfig(canonical, parsedCourses)
            )
        } catch (_: Throwable) {
            RegistrationHelperValidation(errorMessage = "Invalid JSON. Check commas, quotes, and brackets.")
        }
    }

    fun normalizeCourseName(value: String): String =
        value.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)

    fun normalizeSection(value: String): String =
        value.trim().replace(Regex("\\s+"), " ").uppercase(Locale.ROOT)
}
