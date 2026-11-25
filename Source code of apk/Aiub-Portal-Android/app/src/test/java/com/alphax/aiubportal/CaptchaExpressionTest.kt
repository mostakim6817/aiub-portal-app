package com.alphax.aiubportal

import com.alphax.aiubportal.core.ocr.CaptchaEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptchaExpressionTest {

    @Test
    fun parsesValidAdditionsAndSubtractions() {
        assertEquals(42, CaptchaEngine.evaluateExpression("16+26=?"))
        assertEquals(90, CaptchaEngine.evaluateExpression("99-9=?"))
        assertEquals(11, CaptchaEngine.evaluateExpression("8 + 3 = ?"))
        assertEquals(0, CaptchaEngine.evaluateExpression("25-25=?"))
        assertEquals(100, CaptchaEngine.evaluateExpression("50+50=?"))
    }

    @Test
    fun rejectsMalformedOrOutOfRangeExpressions() {
        assertNull(CaptchaEngine.evaluateExpression(""))
        assertNull(CaptchaEngine.evaluateExpression("31-38=?"))
        assertNull(CaptchaEngine.evaluateExpression("839-39=?"))
        assertNull(CaptchaEngine.evaluateExpression("99+5=?"))
        assertNull(CaptchaEngine.evaluateExpression("abc"))
    }
}
