package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLoginRetryPolicyTest {

    @Test
    fun allowsTwoAutomaticRetriesAfterTheInitialAttemptThenRequiresLogin() {
        assertEquals(3, OfflineLoginRetryPolicy.MAX_AUTOMATIC_ATTEMPTS)
        assertEquals(2, OfflineLoginRetryPolicy.MAX_RETRIES_AFTER_INITIAL_ATTEMPT)
        assertEquals(OfflineLoginPhase.RETRY_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(0))
        assertTrue(OfflineLoginRetryPolicy.canRetry(0))
        assertEquals(OfflineLoginPhase.RETRY_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(1))
        assertTrue(OfflineLoginRetryPolicy.canRetry(1))
        assertEquals(OfflineLoginPhase.LOGIN_AVAILABLE, OfflineLoginRetryPolicy.phaseAfterFailure(2))
        assertFalse(OfflineLoginRetryPolicy.canRetry(2))
    }

    @Test
    fun backoffGrowsBetweenAutomaticRetriesAndIsBounded() {
        assertEquals(1_000L, OfflineLoginRetryPolicy.delayBeforeRetryMillis(1))
        assertEquals(2_000L, OfflineLoginRetryPolicy.delayBeforeRetryMillis(2))
        assertEquals(2_000L, OfflineLoginRetryPolicy.delayBeforeRetryMillis(3))
    }
}
