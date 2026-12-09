package com.alphax.aiubportal.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.AnimatedProgressBar
import com.alphax.aiubportal.ui.components.NetworkErrorPlaceholder
import com.alphax.aiubportal.ui.components.pressSpring
import com.alphax.aiubportal.ui.components.rememberHapticController
import com.alphax.aiubportal.ui.portal.NoticeAndPdfViewer
import com.alphax.aiubportal.ui.portal.NoticesBottomSheet
import com.alphax.aiubportal.ui.portal.PortalLoadingPlaceholder
import com.alphax.aiubportal.ui.portal.PortalMenuDropdown
import com.alphax.aiubportal.ui.portal.PortalWebSession
import com.alphax.aiubportal.ui.portal.StudentProfileSheet
import com.alphax.aiubportal.ui.portal.formatStudentDisplayName
import com.alphax.aiubportal.ui.portal.formatTodayHeader
import com.alphax.aiubportal.ui.portal.isHomeDashboardUrl
import com.alphax.aiubportal.ui.portal.nameInitials
import com.alphax.aiubportal.ui.portal.resolveSectionTitle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortalTabScreen(
    vm: PortalViewModel,
    isActiveTab: Boolean = true,
    darkTheme: Boolean = true,
    offlineHomeArchivePath: String? = null,
    onOpenSettings: () -> Unit = {}
) {
    val profile by vm.profile.collectAsState()
    val authState by vm.authenticator.authState.collectAsState()
    val portalStartUrl = remember(authState) {
        PortalSessionClient.resolvePortalUrl(vm.authenticator.entryUrl)
    }
    val haptics = rememberHapticController()
    val progress by PortalWebSession.loadFraction.collectAsState()
    val rawTitle by PortalWebSession.pageTitle.collectAsState()
    val currentUrl by PortalWebSession.activeUrl.collectAsState()
    val canBack by PortalWebSession.backAvailable.collectAsState()
    val canForward by PortalWebSession.forwardAvailable.collectAsState()
    val errorText by PortalWebSession.errorText.collectAsState()
    val ready by PortalWebSession.initialLoadComplete.collectAsState()
    val unreadNotices by PortalWebSession.unreadNoticeCount.collectAsState()
    val noticeFeed by PortalWebSession.noticeFeed.collectAsState()
    val noticeSyncTick by PortalWebSession.noticeSyncCounter.collectAsState()
    val drawerOpen by PortalWebSession.drawerExpanded.collectAsState()
    val topBarOpen by PortalWebSession.topBarVisible.collectAsState()
    val openNotice by PortalWebSession.openNoticeOverlay.collectAsState()
    val registrationHelper by PortalWebSession.registrationHelperState.collectAsState()

    var overflowOpen by remember { mutableStateOf(false) }
    var profileModalOpen by remember { mutableStateOf(false) }
    var noticesModalOpen by remember { mutableStateOf(false) }

    val onHomePage = remember(currentUrl, offlineHomeArchivePath) {
        offlineHomeArchivePath != null || isHomeDashboardUrl(currentUrl)
    }
    val sectionLabel = remember(currentUrl, rawTitle) { resolveSectionTitle(currentUrl, rawTitle) }

    val fileCallbackHolder = remember { arrayOfNulls<ValueCallback<Array<Uri>>>(1) }
    val fileChooserLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallbackHolder[0]
        fileCallbackHolder[0] = null
        cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
    }

    DisposableEffect(Unit) {
        PortalWebSession.attachPreferences(vm.preferences)
        PortalWebSession.onShowToast = { vm.showMessage(it) }
        PortalWebSession.onSessionTimedOut = {
            Handler(Looper.getMainLooper()).post { vm.handleSessionExpired() }
        }
        PortalWebSession.onRequestSettingsTab = onOpenSettings
        PortalWebSession.onSettingsSyncedFromWeb = { vm.syncExtensionTogglesFromStore() }
        PortalWebSession.onOpenInAppNotice = { url, title ->
            if (!vm.openAiubNotice(url, title)) {
                noticesModalOpen = true
                vm.showMessage("You are offline. Your saved notices remain available here.")
            }
        }
        PortalWebSession.onRequestLivePortalAction = vm::connectToPortalAction
        PortalWebSession.onHomeArchiveSaved = vm::cacheHomeArchive
        PortalWebSession.onOpenFilePicker = { params, callback ->
            fileCallbackHolder[0]?.onReceiveValue(null)
            fileCallbackHolder[0] = callback
            val intent = runCatching { params.createIntent() }
                .getOrElse { Intent(Intent.ACTION_GET_CONTENT).setType("*/*") }
            try {
                fileChooserLauncher.launch(intent)
                true
            } catch (_: Throwable) {
                fileCallbackHolder[0] = null
                false
            }
        }
        onDispose {
            PortalWebSession.onShowToast = null
            PortalWebSession.onSessionTimedOut = null
            PortalWebSession.onRequestSettingsTab = null
            PortalWebSession.onSettingsSyncedFromWeb = null
            PortalWebSession.onOpenInAppNotice = null
            PortalWebSession.onRequestLivePortalAction = null
            PortalWebSession.onHomeArchiveSaved = null
            PortalWebSession.onOpenFilePicker = null
            fileCallbackHolder[0]?.onReceiveValue(null)
            fileCallbackHolder[0] = null
        }
    }

    LaunchedEffect(offlineHomeArchivePath, portalStartUrl) {
        if (offlineHomeArchivePath != null) {
            PortalWebSession.showOfflineHomeArchive(offlineHomeArchivePath)
        } else {
            PortalWebSession.returnToOnlinePortal(portalStartUrl)
        }
    }

    LaunchedEffect(darkTheme) { PortalWebSession.updateDarkTheme(darkTheme) }

    LaunchedEffect(isActiveTab, openNotice) {
        if ((!isActiveTab || openNotice != null) && PortalWebSession.isRegistrationHelperRunning()) {
            vm.stopRegistrationHelper()
        }
        PortalWebSession.pullToRefresh?.visibility =
            if (isActiveTab && openNotice == null) View.VISIBLE else View.INVISIBLE
        if (isActiveTab && openNotice == null) {
            PortalWebSession.handlePortalTabResumed()
            PortalWebSession.refreshNoticesIfStale()
        }
    }

    BackHandler(enabled = isActiveTab && openNotice == null && (drawerOpen || canBack)) {
        if (drawerOpen) {
            PortalWebSession.activeWebView?.evaluateJavascript(
                "window.__aiubToggleMenuDrawer && window.__aiubToggleMenuDrawer(false);",
                null
            )
        } else {
            PortalWebSession.activeWebView?.goBack()
        }
    }

    val refreshAccent = MaterialTheme.colorScheme.primary.toArgb()

    Box(
        Modifier
            .fillMaxSize()
            .alpha(if (isActiveTab) 1f else 0f)
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = openNotice == null && (topBarOpen || drawerOpen),
                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(240, easing = FastOutSlowInEasing)) { -it / 2 } + fadeIn(tween(180)),
                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { -it / 2 } + fadeOut(tween(140))
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (onHomePage) {
                        val studentName = profile?.fullName?.takeIf { it.isNotBlank() }
                            ?.let(::formatStudentDisplayName)
                            ?: vm.authenticator.signedInUser.ifBlank { "Student" }
                        val dateLabel = remember { formatTodayHeader() }

                        Row(
                            Modifier.fillMaxWidth().padding(start = 14.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    studentName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    dateLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (offlineHomeArchivePath != null && isActiveTab) {
                                IconButton(
                                    onClick = {
                                        haptics.tick()
                                        vm.connectToPortalHome()
                                    },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        Icons.Default.CloudOff,
                                        contentDescription = "Connect to live portal",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        haptics.tick()
                                        if (!vm.openAiubNoticesPage()) noticesModalOpen = true
                                    },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    BadgedBox(
                                        badge = {
                                            if (unreadNotices > 0) {
                                                Badge(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White) {
                                                    Text(if (unreadNotices > 99) "99+" else unreadNotices.toString(), fontSize = 9.sp)
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.Notifications,
                                            contentDescription = "AIUB Notices",
                                            tint = MaterialTheme.colorScheme.onBackground
                                        )
                                    }
                                }
                            }
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .pressSpring()
                                    .clickable { haptics.tick(); profileModalOpen = true },
                                contentAlignment = Alignment.Center
                            ) {
                                val photo = profile?.avatar
                                if (photo != null) {
                                    Image(photo.asImageBitmap(), "Profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                                } else {
                                    Text(nameInitials(studentName), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                            Box {
                                IconButton(onClick = { haptics.tick(); overflowOpen = true }, modifier = Modifier.size(38.dp)) {
                                    Icon(Icons.Default.MoreVert, "More", tint = MaterialTheme.colorScheme.onBackground)
                                }
                                PortalMenuDropdown(
                                    expanded = overflowOpen,
                                    onDismiss = { overflowOpen = false },
                                    canBack = canBack,
                                    canFwd = canForward,
                                    onBack = { PortalWebSession.activeWebView?.goBack() },
                                    onHome = { PortalWebSession.returnToPortalHome() },
                                    onRefresh = { PortalWebSession.reloadIfRegistrationHelperStopped() },
                                    onFwd = { PortalWebSession.activeWebView?.goForward() },
                                    onOpenBrowser = {
                                        val target = PortalWebSession.activeUrl.value.ifEmpty { PortalSessionClient.PORTAL_ORIGIN }
                                        runCatching {
                                            PortalWebSession.activeWebView?.context?.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    },
                                    onSignOut = { vm.signOut() }
                                )
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AnimatedVisibility(
                                visible = !drawerOpen,
                                enter = expandHorizontally(tween(180)) + fadeIn(tween(140)),
                                exit = shrinkHorizontally(tween(150)) + fadeOut(tween(110))
                            ) {
                                IconButton(
                                    onClick = {
                                        haptics.tick()
                                        PortalWebSession.activeWebView?.evaluateJavascript(
                                            "(function(){try{" +
                                                "window.__aiubEnsureSidebarEnhanced && window.__aiubEnsureSidebarEnhanced();" +
                                                "if(window.__aiubToggleMenuDrawer){window.__aiubToggleMenuDrawer();return;}" +
                                                "var b=document.querySelector('[data-toggle=\"offcanvas\"], .navbar-toggle');" +
                                                "if(b){b.click();return;}" +
                                                "var s=document.getElementById('navigation-bar');" +
                                                "if(s){s.classList.remove('hidden-xs','hidden-sm');s.style.display='block';s.scrollIntoView({behavior:'smooth'});}" +
                                                "}catch(e){}})();",
                                            null
                                        )
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Menu, "Menu", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(31.dp))
                                }
                            }
                            Text(
                                sectionLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = if (drawerOpen) 12.dp else 6.dp, end = 6.dp)
                            )
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    if (!vm.openAiubNoticesPage()) {
                                        noticesModalOpen = true
                                    }
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                BadgedBox(
                                    badge = {
                                        if (unreadNotices > 0) {
                                            Badge(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White) {
                                                Text(
                                                    if (unreadNotices > 99) "99+" else unreadNotices.toString(),
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                ) {
                                    Icon(Icons.Default.Notifications, "AIUB Notices", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(20.dp))
                                }
                            }
                            Box(
                                Modifier
                                    .padding(horizontal = 2.dp)
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .pressSpring()
                                    .clickable { haptics.tick(); profileModalOpen = true },
                                contentAlignment = Alignment.Center
                            ) {
                                val photo = profile?.avatar
                                if (photo != null) {
                                    Image(photo.asImageBitmap(), "Profile", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                                } else {
                                    Text(
                                        nameInitials(formatStudentDisplayName(profile?.fullName)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                            Box {
                                IconButton(onClick = { haptics.tick(); overflowOpen = true }, modifier = Modifier.size(38.dp)) {
                                    Icon(Icons.Default.MoreVert, "More", tint = MaterialTheme.colorScheme.onBackground)
                                }
                                PortalMenuDropdown(
                                    expanded = overflowOpen,
                                    onDismiss = { overflowOpen = false },
                                    canBack = canBack,
                                    canFwd = canForward,
                                    onBack = { PortalWebSession.activeWebView?.goBack() },
                                    onHome = { PortalWebSession.returnToPortalHome() },
                                    onRefresh = { PortalWebSession.reloadIfRegistrationHelperStopped() },
                                    onFwd = { PortalWebSession.activeWebView?.goForward() },
                                    onOpenBrowser = {
                                        val target = PortalWebSession.activeUrl.value.ifEmpty { PortalSessionClient.PORTAL_ORIGIN }
                                        runCatching {
                                            PortalWebSession.activeWebView?.context?.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    },
                                    onSignOut = { vm.signOut() }
                                )
                            }
                        }
                    }
                    if (registrationHelper.enabled) {
                        RegistrationHelperHeader(
                            state = registrationHelper,
                            onStart = { haptics.tick(); vm.startRegistrationHelper() },
                            onStop = { haptics.tick(); vm.stopRegistrationHelper() }
                        )
                    }
                    if (!onHomePage || registrationHelper.enabled) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    }
                }
            }

            if (progress < 1f) AnimatedProgressBar(progress, heightDp = 3)

            Box(Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val wv = PortalWebSession.obtainWebView(
                            ctx,
                            portalStartUrl,
                            darkTheme,
                            offlineHomeArchivePath = offlineHomeArchivePath
                        )
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        val swipe = SwipeRefreshLayout(ctx).apply {
                            addView(wv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                            setColorSchemeColors(refreshAccent)
                            setDistanceToTriggerSync((130 * ctx.resources.displayMetrics.density).toInt())
                            setOnChildScrollUpCallback { _, _ ->
                                PortalWebSession.swipeRefreshLocked || PortalWebSession.activeWebView?.canScrollVertically(-1) == true
                            }
                            setOnRefreshListener { PortalWebSession.reloadIfRegistrationHelperStopped() }
                            visibility = if (isActiveTab && openNotice == null) View.VISIBLE else View.INVISIBLE
                        }
                        PortalWebSession.pullToRefresh = swipe
                        swipe
                    },
                    update = { swipe ->
                        if (PortalWebSession.activeWebView == null) {
                            val wv = PortalWebSession.obtainWebView(
                                swipe.context,
                                portalStartUrl,
                                darkTheme,
                                offlineHomeArchivePath = offlineHomeArchivePath
                            )
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            swipe.removeAllViews()
                            swipe.addView(
                                wv,
                                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            )
                            swipe.setOnChildScrollUpCallback { _, _ ->
                                PortalWebSession.swipeRefreshLocked ||
                                    PortalWebSession.activeWebView?.canScrollVertically(-1) == true
                            }
                            PortalWebSession.pullToRefresh = swipe
                        }
                        swipe.visibility = if (isActiveTab && openNotice == null) View.VISIBLE else View.INVISIBLE
                    }
                )

                androidx.compose.animation.AnimatedVisibility(visible = !ready, enter = fadeIn(), exit = fadeOut(tween(500))) {
                    PortalLoadingPlaceholder(darkTheme = darkTheme)
                }

                if (errorText != null) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        NetworkErrorPlaceholder(errorText!!) {
                            haptics.click()
                            PortalWebSession.errorText.value = null
                            PortalWebSession.reloadIfRegistrationHelperStopped()
                        }
                    }
                }
            }
        }

        val currentNotice = openNotice
        if (currentNotice != null) {
            NoticeAndPdfViewer(
                initialUrl = currentNotice.first,
                initialTitle = currentNotice.second,
                darkTheme = darkTheme,
                onMarkRead = { url -> PortalWebSession.markNoticeRead(url) },
                onClose = { PortalWebSession.dismissNoticeOverlay() }
            )
        }
    }

    if (profileModalOpen) {
        ModalBottomSheet(
            onDismissRequest = { profileModalOpen = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            StudentProfileSheet(profile)
        }
    }

    if (noticesModalOpen) {
        ModalBottomSheet(
            onDismissRequest = { noticesModalOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            NoticesBottomSheet(
                notices = noticeFeed,
                preferences = vm.preferences,
                syncVersion = noticeSyncTick,
                onMarkAllRead = {
                    haptics.tick()
                    PortalWebSession.markAllNoticesRead()
                },
                onClearAll = {
                    haptics.tick()
                    PortalWebSession.clearNoticeTray()
                },
                onSelectNotice = { entry ->
                    haptics.tick()
                    PortalWebSession.markNoticeRead(entry.canonicalId)
                    if (vm.openAiubNotice(entry.linkUrl, entry.headline)) {
                        noticesModalOpen = false
                    } else {
                        vm.showMessage("You are offline. Your saved notices remain available here.")
                    }
                },
                onViewArchive = {
                    haptics.tick()
                    if (vm.openAiubNoticesPage()) {
                        noticesModalOpen = false
                    } else {
                        vm.showMessage("AIUB Notices are unavailable offline. Your saved notices remain available here.")
                    }
                }
            )
        }
    }
}
