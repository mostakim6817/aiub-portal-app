package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeStartupPolicyTest {

    @Test
    fun cachedHomeIsPrioritizedWhileBackgroundSignInIsPending() {
        assertTrue(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun cachedHomeRemainsAvailableOfflineButLivePortalReplacesItWhenOnline() {
        assertTrue(OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = true,
            cachedHomeWasVisible = true,
            manualLoginInProgress = false,
            portalActionRequested = false,
            livePortalAvailable = false
        ))
        assertFalse(OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = true,
            cachedHomeWasVisible = true,
            manualLoginInProgress = false,
            portalActionRequested = false,
            livePortalAvailable = true
        ))
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = false,
            livePortalAvailable = true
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
    fun noCachedHomeNeverRendersCachedHome() {
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = false,
            userSignedOutManually = false,
            manualLoginInProgress = false
        ))
    }

    @Test
    fun livePortalAvailabilityTakesPrecedenceOverCachedHome() {
        assertFalse(OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = true,
            userSignedOutManually = false,
            manualLoginInProgress = false,
            livePortalAvailable = true
        ))
    }

    @Test
    fun explicitLoginOrPortalActionLeavesTheCachedHomeForLivePortal() {
        assertFalse(OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = true,
            cachedHomeWasVisible = true,
            manualLoginInProgress = true,
            portalActionRequested = false
        ))
        assertFalse(OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = true,
            cachedHomeWasVisible = true,
            manualLoginInProgress = false,
            portalActionRequested = true
        ))
        assertFalse(OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = false,
            cachedHomeWasVisible = true,
            manualLoginInProgress = false,
            portalActionRequested = false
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
