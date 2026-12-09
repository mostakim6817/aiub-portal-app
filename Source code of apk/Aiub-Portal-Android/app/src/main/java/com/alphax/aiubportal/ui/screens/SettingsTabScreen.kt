package com.alphax.aiubportal.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.GroupCaption
import com.alphax.aiubportal.ui.components.PillSwitch
import com.alphax.aiubportal.ui.components.SurfaceCard
import com.alphax.aiubportal.ui.components.pressSpring
import com.alphax.aiubportal.ui.components.rememberHapticController

private data class PlusModuleDescriptor(val key: String, val title: String, val description: String)

private val portalPlusDescriptors = listOf(
    PlusModuleDescriptor("generalUI", "Enhanced UI & Navigation", "Modern sidebar, navbar, live AIUB notices, and homepage dashboard"),
    PlusModuleDescriptor("offeredFilters", "Offered Courses Filter", "Filter offered courses, detect time clashes, and export PNG routine"),
    PlusModuleDescriptor("registration", "Registration Enhancements", "Academic and Home Registration cards with fee & credit summary"),
    PlusModuleDescriptor("dropApplication", "Drop Application", "Course drop cards with refund eligibility badge"),
    PlusModuleDescriptor("courseAndResults", "Course & Results", "Upgraded course cards and assessment mark breakdown"),
    PlusModuleDescriptor("gradeReport", "Grade Reports", "By Semester & By Curriculum charts, CGPA stats, and tables"),
    PlusModuleDescriptor("examRoutine", "Exam Routine Builder", "Visual exam schedule cards with PNG export"),
    PlusModuleDescriptor("curriculum", "Curriculum View", "Prerequisite tracking and color-coded status"),
    PlusModuleDescriptor("financials", "Financial Dashboard", "Balance summary card and collapsible semester ledger"),
    PlusModuleDescriptor("paymentHistory", "Payment History", "Summary cards and redesigned online payment table"),
    PlusModuleDescriptor("profile", "Profile & Password", "Enhanced student profile dashboard and change password UI")
)

@Composable
fun SettingsTabScreen(vm: PortalViewModel) {
    val settings by vm.settings.collectAsState()
    val haptics = rememberHapticController()
    var clearCredsDialog by remember { mutableStateOf(false) }
    var signOutDialog by remember { mutableStateOf(false) }
    var aboutDialog by remember { mutableStateOf(false) }
    var expandModules by remember { mutableStateOf(false) }
    var helperEditorOpen by remember { mutableStateOf(false) }
    var savedHelperJson by remember { mutableStateOf(vm.preferences.registrationHelperConfigJson) }
    var helperEditorText by remember { mutableStateOf(savedHelperJson) }
    var helperEditorError by remember { mutableStateOf<String?>(null) }
    val helperValidation = remember(savedHelperJson) {
        RegistrationHelperConfigParser.validateAndNormalize(savedHelperJson)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
        )

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Column {
                    GroupCaption("Appearance")
                    SurfaceCard {
                        Column {
                            Text("Theme", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Controls both app screens and the portal website",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ThemeOptionButton("Auto", Icons.Default.SettingsBrightness, settings.themeMode == "auto", Modifier.weight(1f)) {
                                    vm.mutateSettings { it.copy(themeMode = "auto") }
                                }
                                ThemeOptionButton("Light", Icons.Default.LightMode, settings.themeMode == "light", Modifier.weight(1f)) {
                                    vm.mutateSettings { it.copy(themeMode = "light") }
                                }
                                ThemeOptionButton("Dark", Icons.Default.DarkMode, settings.themeMode == "dark", Modifier.weight(1f)) {
                                    vm.mutateSettings { it.copy(themeMode = "dark") }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Login & Captcha")
                    SurfaceCard {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            ToggleOptionRow(
                                "Auto captcha solver",
                                "Solves the login captcha automatically using on-device OCR",
                                settings.autoSolveCaptcha
                            ) { v -> vm.mutateSettings { it.copy(autoSolveCaptcha = v) } }

                            ToggleOptionRow(
                                "Auto login on launch",
                                "Use saved details at launch and retry when internet returns",
                                settings.autoSignIn
                            ) { v -> vm.mutateSettings { it.copy(autoSignIn = v) } }

                            Column {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Captcha retry limit", style = MaterialTheme.typography.titleSmall)
                                    Text("${settings.captchaAttemptLimit}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(
                                    "How many times the solver refreshes the captcha before asking you",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Slider(
                                    value = settings.captchaAttemptLimit.toFloat(),
                                    onValueChange = { vm.mutateSettings { s -> s.copy(captchaAttemptLimit = it.toInt()) } },
                                    valueRange = 5f..50f,
                                    steps = 8
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Gesture")
                    SurfaceCard {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ToggleOptionRow(
                                "Customize",
                                "Enhanced UI, course filters, clash detector, grade charts, exam builder, and live notices",
                                settings.portalPlusActive
                            ) { v -> vm.mutateSettings { it.copy(portalPlusActive = v) } }

                            AnimatedVisibility(visible = settings.portalPlusActive) {
                                val enabledCount = portalPlusDescriptors.count { settings.moduleToggles[it.key] ?: true }
                                Column {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable { haptics.tick(); expandModules = !expandModules }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Modules", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "$enabledCount of ${portalPlusDescriptors.size} enabled",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Icon(
                                            if (expandModules) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = if (expandModules) "Collapse" else "Expand",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    AnimatedVisibility(visible = expandModules) {
                                        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            portalPlusDescriptors.forEach { mod ->
                                                val checked = settings.moduleToggles[mod.key] ?: true
                                                ToggleOptionRow(mod.title, mod.description, checked) { v ->
                                                    vm.mutateSettings { s ->
                                                        val next = s.moduleToggles.toMutableMap()
                                                        next[mod.key] = v
                                                        s.copy(moduleToggles = next)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Saved credentials")
                    SurfaceCard {
                        Column {
                            if (vm.preferences.hasSavedLogin) {
                                Text("Signed in as ${vm.preferences.savedUserId}", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Stored encrypted on this device only",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { haptics.click(); clearCredsDialog = true }) {
                                    Text("Remove saved login", color = MaterialTheme.colorScheme.error)
                                }
                            } else {
                                Text(
                                    "No login saved. Tick “Save login details” on the login screen to store them.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Preferences")
                    SurfaceCard {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            ToggleOptionRow("Haptic feedback", "Subtle vibrations on taps and toggles", settings.hapticsEnabled) { v ->
                                vm.mutateSettings { it.copy(hapticsEnabled = v) }
                                if (v) haptics.testPulse()
                            }
                            ToggleOptionRow("Animations", "Entrance, press and progress animations", settings.animationsEnabled) { v ->
                                vm.mutateSettings { it.copy(animationsEnabled = v) }
                            }
                            ToggleOptionRow("Download notifications", "Live progress and completion in the notification bar", settings.downloadAlerts) { v ->
                                vm.mutateSettings { it.copy(downloadAlerts = v) }
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Advanced")
                    SurfaceCard {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ToggleOptionRow(
                                "Registration Helper",
                                "Open Registration from the dashboard, load course sections in parallel, and follow each course’s cooldown. Final submission and payment stay manual.",
                                settings.registrationHelperEnabled
                            ) { enabled ->
                                haptics.tick()
                                vm.mutateSettings { it.copy(registrationHelperEnabled = enabled) }
                            }

                            if (settings.registrationHelperEnabled) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        if (helperValidation.isValid) "${helperValidation.config?.courseCount ?: 0} courses saved" else "No valid course plan saved",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (helperValidation.isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        "Paste a Builder JSON plan. Course names and section labels are normalized before use.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = {
                                    haptics.tick()
                                    helperEditorText = savedHelperJson
                                    helperEditorError = null
                                    helperEditorOpen = true
                                }) {
                                    Text(if (helperValidation.isValid) "Edit course plan" else "Add course plan")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Session")
                    SurfaceCard {
                        Column {
                            Text(
                                "You log in fresh every time the app opens. When the portal's own timeout ends your session, the app logs out with it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { haptics.click(); signOutDialog = true }) {
                                Icon(Icons.AutoMirrored.Filled.Logout, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.width(8.dp))
                                Text("Log out now", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("About")
                    SurfaceCard {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .pressSpring()
                                .clickable { haptics.tick(); aboutDialog = true }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("About", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "App info, version 1.0.7 & developer details",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    if (helperEditorOpen) {
        AlertDialog(
            onDismissRequest = { helperEditorOpen = false },
            title = { Text("Registration course plan") },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "Paste or edit JSON from the Builder. Saving validates the whole plan; course names and preferred section labels are normalized.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = helperEditorText,
                            onValueChange = {
                                helperEditorText = it
                                helperEditorError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Course plan JSON") },
                            placeholder = { Text("Paste JSON with a version and courses array") },
                            minLines = 8,
                            maxLines = 12,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            isError = helperEditorError != null
                        )
                        IconButton(
                            onClick = {
                                helperEditorText = ""
                                helperEditorError = null
                            },
                            enabled = helperEditorText.isNotEmpty(),
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp).size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Clear,
                                contentDescription = "Clear course plan JSON",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (helperEditorError != null) {
                        Text(
                            helperEditorError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Text(
                            "Section order is a preference list. Example: CHEMISTRY → B, then D, then K. No final confirmation or payment is automated.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val validation = vm.saveRegistrationHelperConfig(helperEditorText)
                    val config = validation.config
                    if (config != null) {
                        savedHelperJson = config.canonicalJson
                        helperEditorText = config.canonicalJson
                        helperEditorError = null
                        helperEditorOpen = false
                    } else {
                        helperEditorError = validation.errorMessage ?: "Invalid course plan."
                    }
                }) { Text("Validate & Save") }
            },
            dismissButton = {
                TextButton(onClick = { helperEditorOpen = false }) { Text("Cancel") }
            }
        )
    }

    if (aboutDialog) {
        val uriHandler = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { aboutDialog = false },
            icon = { Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp)) },
            title = { Text("Aiub Portal · v1.0.7") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "An unofficial student companion app for portal.aiub.edu featuring fast auto-login, encrypted credential storage, in-app notice & PDF viewing, dark mode, and mobile-first Portal+ tools. Not affiliated with AIUB.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    Text("Version: 1.0.7 (Build 8)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                    Text("Developed by Alpha.X", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable {
                                haptics.tick()
                                runCatching { uriHandler.openUri("https://t.me/me_alpha_x") }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Contact on Telegram", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("@me_alpha_x", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { aboutDialog = false }) { Text("Close") } }
        )
    }

    if (clearCredsDialog) {
        AlertDialog(
            onDismissRequest = { clearCredsDialog = false },
            title = { Text("Remove saved login?") },
            text = { Text("You will need to type your ID and password next time.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.preferences.wipeSavedCredentials()
                    vm.showMessage("Saved login removed")
                    clearCredsDialog = false
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { clearCredsDialog = false }) { Text("Cancel") } }
        )
    }

    if (signOutDialog) {
        AlertDialog(
            onDismissRequest = { signOutDialog = false },
            title = { Text("Log out?") },
            text = { Text("The current session will be cleared.") },
            confirmButton = {
                TextButton(onClick = {
                    signOutDialog = false
                    vm.signOut()
                }) { Text("Log out", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { signOutDialog = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ToggleOptionRow(title: String, subtitle: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        PillSwitch(checked = checked, onToggle = onToggle)
    }
}

@Composable
private fun ThemeOptionButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val haptics = rememberHapticController()
    val container by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        label = "themeBtnBg"
    )
    val content = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .pressSpring()
            .clickable { haptics.tick(); onClick() }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = content, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
    }
}
