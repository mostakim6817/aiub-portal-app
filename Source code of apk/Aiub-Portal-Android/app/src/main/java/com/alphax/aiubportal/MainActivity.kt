package com.alphax.aiubportal

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import com.alphax.aiubportal.core.model.DownloadPhase
import com.alphax.aiubportal.core.model.PortalAuthState
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.LocalFeedbackHaptics
import com.alphax.aiubportal.ui.components.rememberHapticController
import com.alphax.aiubportal.ui.portal.PortalWebSession
import com.alphax.aiubportal.ui.screens.DownloadsTabScreen
import com.alphax.aiubportal.ui.screens.LoginScreen
import com.alphax.aiubportal.ui.screens.OfflineHomeScreen
import com.alphax.aiubportal.ui.screens.PortalTabScreen
import com.alphax.aiubportal.ui.screens.SettingsTabScreen
import com.alphax.aiubportal.ui.theme.PortalTheme

class MainActivity : ComponentActivity() {
    private lateinit var portalViewModel: PortalViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        val vm = ViewModelProvider(this)[PortalViewModel::class.java]
        portalViewModel = vm
        enableEdgeToEdge()
        val launchTab = intent?.getStringExtra("tab")
        setContent {
            val settings by vm.settings.collectAsState()
            val authState by vm.authenticator.authState.collectAsState()
            val startupReady by vm.startupReady.collectAsState()
            val cachedHomeVisible by vm.cachedHomeVisible.collectAsState()
            val cachedHomeArchivePath by vm.cachedHomeArchivePath.collectAsState()
            val offlineSnapshot by vm.offlineSnapshot.collectAsState()
            val loginScreenRequested by vm.loginScreenRequested.collectAsState()
            val isDark = when (settings.themeMode) {
                "dark" -> true
                "light" -> false
                else -> isSystemInDarkTheme()
            }
            val rootView = LocalView.current
            if (!rootView.isInEditMode) {
                SideEffect {
                    val win = (rootView.context as? Activity)?.window ?: return@SideEffect
                    WindowCompat.getInsetsController(win, rootView).apply {
                        isAppearanceLightStatusBars = !isDark
                        isAppearanceLightNavigationBars = !isDark
                    }
                }
            }
            PortalTheme(themeMode = settings.themeMode, motionEnabled = settings.animationsEnabled) {
                CompositionLocalProvider(LocalFeedbackHaptics provides settings.hapticsEnabled) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        val destination = when {
                            loginScreenRequested -> "login"
                            cachedHomeVisible && (cachedHomeArchivePath != null || offlineSnapshot != null) -> "portal"
                            !startupReady -> "startup"
                            authState is PortalAuthState.Authenticated -> "portal"
                            else -> "login"
                        }
                        AnimatedContent(
                            targetState = destination,
                            transitionSpec = {
                                if (initialState == "startup" || targetState == "startup") {
                                    fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                                } else {
                                    (fadeIn(tween(450)) + scaleIn(initialScale = 0.96f, animationSpec = tween(450)) +
                                        slideInVertically(tween(450)) { it / 18 }) togetherWith fadeOut(tween(220))
                                }
                            },
                            label = "authShell"
                        ) { screen ->
                            when (screen) {
                                "startup" -> StartupScreen()
                                "portal" -> AuthenticatedShell(
                                    vm,
                                    launchTab,
                                    isDark,
                                    cachedHomeVisible = cachedHomeVisible,
                                    offlineHomeArchivePath = cachedHomeArchivePath.takeIf { cachedHomeVisible }
                                )
                                else -> LoginScreen(vm, onUseOffline = vm::returnToOfflineHome)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::portalViewModel.isInitialized) portalViewModel.onAppForegrounded()
    }
}

@Composable
private fun StartupScreen() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(R.drawable.aiub_logo),
                contentDescription = null,
                modifier = Modifier.size(72.dp)
            )
            Spacer(Modifier.height(16.dp))
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
}

private data class NavDestination(val id: String, val label: String, val activeIcon: ImageVector, val idleIcon: ImageVector)

private val appDestinations = listOf(
    NavDestination("portal", "Home", Icons.Filled.Home, Icons.Outlined.Home),
    NavDestination("downloads", "Files", Icons.Filled.Folder, Icons.Outlined.Folder),
    NavDestination("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
)

@Composable
private fun AuthenticatedShell(
    vm: PortalViewModel,
    launchTab: String?,
    darkTheme: Boolean,
    cachedHomeVisible: Boolean,
    offlineHomeArchivePath: String? = null
) {
    var selectedTab by rememberSaveable(offlineHomeArchivePath != null) {
        mutableStateOf(if (offlineHomeArchivePath == null && launchTab == "downloads") "downloads" else "portal")
    }
    val snackbarHost = remember { SnackbarHostState() }
    val haptics = rememberHapticController()
    val downloads by DownloadRepository.entries.collectAsState()
    val runningCount = downloads.count { it.phase == DownloadPhase.ACTIVE || it.phase == DownloadPhase.QUEUED }
    val offlineSnapshot by vm.offlineSnapshot.collectAsState()
    val showOfflineHome = cachedHomeVisible && offlineHomeArchivePath == null && offlineSnapshot != null
    val overlayOpen by PortalWebSession.openNoticeOverlay.collectAsState()
    val bottomNavVisible by PortalWebSession.bottomBarVisible.collectAsState()
    val renderBottomNav = selectedTab != "portal" || overlayOpen == null || bottomNavVisible

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else if (Build.VERSION.SDK_INT == 28) permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    LaunchedEffect(Unit) {
        vm.snackbarEvents.collect { snackbarHost.showSnackbar(it) }
    }

    BackHandler(enabled = selectedTab != "portal") {
        selectedTab = "portal"
    }

    fun selectTab(destId: String) {
        haptics.tick()
        if (destId == "portal") {
            selectedTab = "portal"
            PortalWebSession.dismissNoticeOverlay()
            PortalWebSession.returnToPortalHome()
            return
        }
        if (selectedTab != destId) selectedTab = destId
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            AnimatedVisibility(
                visible = renderBottomNav,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
            ) {
                Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
                    Column(Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .height(54.dp)
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            appDestinations.forEach { dest ->
                                val active = selectedTab == dest.id
                                val interaction = remember { MutableInteractionSource() }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(interactionSource = interaction, indication = null) { selectTab(dest.id) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(48.dp)
                                            .height(25.dp)
                                            .clip(RoundedCornerShape(13.dp))
                                            .background(if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                        if (dest.id == "downloads" && runningCount > 0) {
                                            BadgedBox(badge = { Badge { Text("$runningCount", fontSize = 9.sp) } }) {
                                                Icon(if (active) dest.activeIcon else dest.idleIcon, dest.label, tint = tint, modifier = Modifier.size(19.dp))
                                            }
                                        } else {
                                            Icon(if (active) dest.activeIcon else dest.idleIcon, dest.label, tint = tint, modifier = Modifier.size(19.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        dest.label,
                                        fontSize = 11.sp,
                                        lineHeight = 13.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets)) {
            if (showOfflineHome) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .alpha(if (selectedTab == "portal") 1f else 0f)
                ) {
                    OfflineHomeScreen(
                        vm = vm,
                        snapshot = offlineSnapshot!!,
                        darkTheme = darkTheme,
                        onConnect = vm::connectToPortalHome,
                        onSignOut = vm::signOut
                    )
                }
            } else {
                PortalTabScreen(
                    vm = vm,
                    isActiveTab = selectedTab == "portal",
                    darkTheme = darkTheme,
                    offlineHomeArchivePath = offlineHomeArchivePath,
                    onOpenSettings = {
                        haptics.tick()
                        selectedTab = "settings"
                    }
                )
            }
            AnimatedVisibility(visible = selectedTab == "downloads", enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    DownloadsTabScreen(vm)
                }
            }
            AnimatedVisibility(visible = selectedTab == "settings", enter = fadeIn(tween(180)), exit = fadeOut(tween(140))) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SettingsTabScreen(vm)
                }
            }
        }
    }
}
