package com.alphax.aiubportal.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.alphax.aiubportal.R
import com.alphax.aiubportal.core.model.PortalAuthState
import com.alphax.aiubportal.core.offline.OfflineLoginPhase
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.PillSwitch
import com.alphax.aiubportal.ui.components.StaggeredAppear
import com.alphax.aiubportal.ui.components.pressSpring
import com.alphax.aiubportal.ui.components.rememberHapticController
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(vm: PortalViewModel, onUseOffline: (() -> Unit)? = null) {
    val authState by vm.authenticator.authState.collectAsState()
    val settings by vm.settings.collectAsState()
    val offlineLoginUi by vm.offlineLoginUi.collectAsState()
    val offlineSnapshot by vm.offlineSnapshot.collectAsState()
    val cachedHomeArchivePath by vm.cachedHomeArchivePath.collectAsState()
    val silentAutoSignIn by vm.silentAutoSignIn.collectAsState()
    val haptics = rememberHapticController()
    val scope = rememberCoroutineScope()

    var studentId by remember { mutableStateOf(vm.preferences.savedUserId) }
    var password by remember { mutableStateOf(vm.preferences.savedPassword) }
    var rememberCredentials by remember { mutableStateOf(true) }
    var revealPassword by remember { mutableStateOf(false) }
    var captchaInput by remember { mutableStateOf("") }

    val displayedAuthState = if (
        silentAutoSignIn && authState is PortalAuthState.Busy
    ) PortalAuthState.Idle else authState
    val busy = displayedAuthState is PortalAuthState.Busy
    val challenge = authState as? PortalAuthState.ChallengeRequired

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(20.dp))

        StaggeredAppear(0) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Image(painterResource(R.drawable.aiub_logo), "AIUB", modifier = Modifier.size(52.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text("Aiub Portal", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    "American International University-Bangladesh",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(32.dp))

        StaggeredAppear(1) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = studentId,
                    onValueChange = { studentId = it },
                    label = { Text("Student ID (e.g. 24-*****-1)") },
                    leadingIcon = { Icon(Icons.Default.Person, null) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    leadingIcon = { Icon(Icons.Default.Lock, null) },
                    trailingIcon = {
                        IconButton(onClick = { revealPassword = !revealPassword }) {
                            Icon(if (revealPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility, null)
                        }
                    },
                    visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        AnimatedVisibility(visible = challenge != null, enter = fadeIn(), exit = fadeOut()) {
            challenge?.let { item ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .padding(16.dp)
                ) {
                    Text("Solve the captcha", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                                .padding(6.dp)
                        ) {
                            Image(
                                item.captchaBitmap.asImageBitmap(),
                                "Captcha",
                                modifier = Modifier.height(64.dp),
                                contentScale = ContentScale.Fit
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        IconButton(onClick = {
                            haptics.tick()
                            scope.launch { vm.authenticator.requestFreshCaptcha() }
                        }) {
                            Icon(Icons.Default.Refresh, "Refresh captcha", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = captchaInput,
                        onValueChange = { raw -> captchaInput = raw.filter { it.isDigit() || it == '-' } },
                        label = { Text("The answer is") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            haptics.click()
                            vm.authenticator.submitManualAnswer(captchaInput)
                            captchaInput = ""
                        },
                        enabled = captchaInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth().pressSpring(),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Submit answer") }
                }
            }
        }

        AnimatedContent(
            targetState = displayedAuthState,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "authFeedback"
        ) { current ->
            when (current) {
                is PortalAuthState.Busy -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(current.statusText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                is PortalAuthState.Failed -> Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.1f))
                        .padding(12.dp)
                ) {
                    Text(current.reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                else -> Spacer(Modifier.height(8.dp))
            }
        }

        if (offlineLoginUi.phase == OfflineLoginPhase.LOGIN_AVAILABLE &&
            !offlineLoginUi.message.isNullOrBlank()
        ) {
            Text(
                offlineLoginUi.message!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            )
        }

        Spacer(Modifier.height(8.dp))

        StaggeredAppear(2) {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberCredentials, onCheckedChange = { rememberCredentials = it; haptics.tick() })
                    Text("Save login details on this device", style = MaterialTheme.typography.bodyMedium)
                }

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = {
                        haptics.click()
                        vm.authenticator.clearError()
                        vm.signIn(studentId.trim(), password, rememberCredentials)
                    },
                    enabled = !busy && challenge == null && studentId.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(52.dp).pressSpring(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("Log In", style = MaterialTheme.typography.titleMedium)
                }

                if (onUseOffline != null && (offlineSnapshot != null || cachedHomeArchivePath != null)) {
                    TextButton(
                        onClick = {
                            haptics.tick()
                            onUseOffline()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Use offline home")
                    }
                }

                Spacer(Modifier.height(16.dp))

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto captcha solver", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (settings.autoSolveCaptcha) "Solves the login captcha automatically"
                            else "You will type the captcha yourself",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    PillSwitch(
                        checked = settings.autoSolveCaptcha,
                        onToggle = { enabled -> vm.mutateSettings { it.copy(autoSolveCaptcha = enabled) } }
                    )
                }
            }
        }

        Spacer(Modifier.height(32.dp))
        Text(
            "Unofficial student companion · data comes from portal.aiub.edu",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }
}
