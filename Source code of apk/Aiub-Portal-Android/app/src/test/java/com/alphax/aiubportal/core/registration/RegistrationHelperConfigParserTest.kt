package com.alphax.aiubportal.core.registration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RegistrationHelperConfigParserTest {

    @Test
    fun normalizesCourseNamesAndPreferredSectionLabels() {
        val result = RegistrationHelperConfigParser.validateAndNormalize(
            """
                {
                  "version": 1,
                  "courses": [
                    {"name": "  chemistry   lab ", "sections": [" b ", "D", " k  "]}
                  ]
                }
            """.trimIndent()
        )

        val config = result.config ?: throw AssertionError("Expected a valid course plan")
        assertEquals("CHEMISTRY LAB", config.courses.single().name)
        assertEquals(listOf("B", "D", "K"), config.courses.single().sections)
        assertEquals("CHEMISTRY LAB", org.json.JSONObject(config.canonicalJson)
            .getJSONArray("courses").getJSONObject(0).getString("name"))
    }

    @Test
    fun rejectsDuplicateCoursesCaseInsensitively() {
        val result = RegistrationHelperConfigParser.validateAndNormalize(
            """{"version":1,"courses":[{"name":"chemistry","sections":["A"]},{"name":" CHEMISTRY ","sections":["B"]}]}"""
        )

        assertNull(result.config)
        assertFalse(result.errorMessage.isNullOrBlank())
    }

    @Test
    fun rejectsDuplicatePreferredSectionsAndUnsupportedVersions() {
        val duplicateSection = RegistrationHelperConfigParser.validateAndNormalize(
            """{"version":1,"courses":[{"name":"CHEMISTRY","sections":["a"," A "]}]}"""
        )
        val wrongVersion = RegistrationHelperConfigParser.validateAndNormalize(
            """{"version":2,"courses":[{"name":"CHEMISTRY","sections":["A"]}]}"""
        )
        val stringVersion = RegistrationHelperConfigParser.validateAndNormalize(
            """{"version":"1","courses":[{"name":"CHEMISTRY","sections":["A"]}]}"""
        )
        val fractionalVersion = RegistrationHelperConfigParser.validateAndNormalize(
            """{"version":1.5,"courses":[{"name":"CHEMISTRY","sections":["A"]}]}"""
        )

        assertNull(duplicateSection.config)
        assertNull(wrongVersion.config)
        assertNull(stringVersion.config)
        assertNull(fractionalVersion.config)
    }
}
