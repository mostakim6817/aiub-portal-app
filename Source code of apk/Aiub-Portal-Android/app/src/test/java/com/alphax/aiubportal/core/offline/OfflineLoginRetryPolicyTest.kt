package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLoginRetryPolicyTest {

    @Test
    fun allowsTwoManualRetriesAfterTheAutomaticAttempt() {
        assertEquals(OfflineLoginPhase.RETRY_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(0))
        assertTrue(OfflineLoginRetryPolicy.canRetry(0))
        assertEquals(OfflineLoginPhase.RETRY_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(1))
        assertTrue(OfflineLoginRetryPolicy.canRetry(1))
        assertEquals(OfflineLoginPhase.LOGIN_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(2))
        assertFalse(OfflineLoginRetryPolicy.canRetry(2))
    }
}
