package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeStartupPolicyTest {

    @Test
    fun cachedHomeIsPrioritizedOnlineAndOfflineDuringBackgroundSignIn() {
        assertTrue(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun cachedHomeRemainsVisibleAfterAutomaticSignInCompletes() {
        assertTrue(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun manualLoginAndSignOutTakePrecedenceOverCachedHome() {
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = true
        ))
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = true,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun noCachedArchiveNeverRendersCachedHome() {
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = false,
            userSignedOutManually = false,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun connectivityFailuresAreDistinguishedFromCredentialFailures() {
        assertTrue(OfflineHomeStartupPolicy.isConnectivityFailure("Portal timed out. Try again."))
        assertTrue(OfflineHomeStartupPolicy.isConnectivityFailure("No internet connection."))
        assertFalse(OfflineHomeStartupPolicy.isConnectivityFailure("Login failed. Check your credentials."))
        assertFalse(OfflineHomeStartupPolicy.isConnectivityFailure("Captcha could not be solved."))
    }
}
