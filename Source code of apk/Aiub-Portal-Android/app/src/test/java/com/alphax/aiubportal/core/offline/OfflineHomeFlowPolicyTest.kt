package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeFlowPolicyTest {
    @Test
    fun offlineHomeUsesNewestSavedPortalPageButOnlineHomeStaysLive() {
        val activePage = CachedHomeArchive("S123", 10L, byteArrayOf(1))
        val pendingPage = CachedHomeArchive("S123", 20L, byteArrayOf(2))

        assertSame(activePage, OfflineHomeFlowPolicy.portalHomePageToDisplay(true, activePage, pendingPage))
        assertSame(pendingPage, OfflineHomeFlowPolicy.portalHomePageToDisplay(false, activePage, pendingPage))
        assertSame(activePage, OfflineHomeFlowPolicy.portalHomePageToDisplay(false, activePage, null))
        assertNull(OfflineHomeFlowPolicy.portalHomePageToDisplay(true, null, pendingPage))
        assertSame(pendingPage, OfflineHomeFlowPolicy.portalHomePageToDisplay(false, null, pendingPage))
    }

    @Test
    fun backgroundLoginOnlyStartsForOnlineSavedCredentialsWhenNotSignedOutOrBusy() {
        fun canStart(
            online: Boolean = true,
            autoSignIn: Boolean = true,
            savedCredentials: Boolean = true,
            signedOut: Boolean = false,
            busy: Boolean = false
        ) = OfflineHomeFlowPolicy.shouldStartBackgroundSignIn(
            internetAvailable = online,
            autoSignInEnabled = autoSignIn,
            hasSavedCredentials = savedCredentials,
            userSignedOut = signedOut,
            authenticationBusy = busy
        )

        assertTrue(canStart())
        assertFalse(canStart(online = false))
        assertFalse(canStart(autoSignIn = false))
        assertFalse(canStart(savedCredentials = false))
        assertFalse(canStart(signedOut = true))
        assertFalse(canStart(busy = true))
    }

    @Test
    fun stagedUpdateRemainsLoadableWhenRefreshStateIsNotReady() {
        assertTrue(OfflineHomeUiState(phase = OfflineHomePhase.FAILED, hasStagedUpdate = true).hasUpdateToLoad)
        assertFalse(OfflineHomeUiState(phase = OfflineHomePhase.FAILED).hasUpdateToLoad)
    }

    @Test
    fun latestQueuedActionWaitsForOnlineAuthenticatedHomeSession() {
        fun canRun(
            online: Boolean = true,
            authenticated: Boolean = true,
            homeReady: Boolean = true,
            pending: Boolean = true
        ) = OfflineHomeFlowPolicy.shouldRunPendingPortalAction(
            internetAvailable = online,
            authenticated = authenticated,
            liveHomeReady = homeReady,
            hasPendingAction = pending
        )

        assertTrue(canRun())
        assertFalse(canRun(online = false))
        assertFalse(canRun(authenticated = false))
        assertFalse(canRun(homeReady = false))
        assertFalse(canRun(pending = false))
    }
}
