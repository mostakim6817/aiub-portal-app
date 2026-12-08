package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeStartupPolicyTest {

    @Test
    fun cachedHomeIsShownWhenOffline() {
        assertTrue(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = true,
                internetAvailable = false,
                userSignedOutManually = false,
                manualLoginInProgress = false,
                automaticSignInInProgress = false,
                networkFailure = false
            )
        )
    }

    @Test
    fun cachedHomeIsShownAsFastFirstFrameDuringAutomaticSignIn() {
        assertTrue(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = true,
                internetAvailable = true,
                userSignedOutManually = false,
                manualLoginInProgress = false,
                automaticSignInInProgress = true,
                networkFailure = false
            )
        )
    }

    @Test
    fun cachedHomeIsUsedAfterNetworkFailuresButNotCredentialFailures() {
        assertTrue(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = true,
                internetAvailable = true,
                userSignedOutManually = false,
                manualLoginInProgress = false,
                automaticSignInInProgress = false,
                networkFailure = true
            )
        )
        assertTrue(OfflineHomeStartupPolicy.isConnectivityFailure("Portal timed out. Try again."))
        assertTrue(OfflineHomeStartupPolicy.isConnectivityFailure("No internet connection."))
        assertFalse(OfflineHomeStartupPolicy.isConnectivityFailure("Login failed. Check your credentials."))
        assertFalse(OfflineHomeStartupPolicy.isConnectivityFailure("Captcha could not be solved."))
    }

    @Test
    fun manualLoginAndSignOutAlwaysTakePrecedenceOverCachedHome() {
        assertFalse(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = true,
                internetAvailable = false,
                userSignedOutManually = false,
                manualLoginInProgress = true,
                automaticSignInInProgress = false,
                networkFailure = false
            )
        )
        assertFalse(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = true,
                internetAvailable = false,
                userSignedOutManually = true,
                manualLoginInProgress = false,
                automaticSignInInProgress = false,
                networkFailure = false
            )
        )
    }

    @Test
    fun noSnapshotNeverRendersCachedHome() {
        assertFalse(
            OfflineHomeStartupPolicy.shouldShowCachedHome(
                hasCachedHome = false,
                internetAvailable = false,
                userSignedOutManually = false,
                manualLoginInProgress = false,
                automaticSignInInProgress = false,
                networkFailure = true
            )
        )
    }
}
