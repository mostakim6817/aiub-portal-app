package com.alphax.aiubportal.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alphax.aiubportal.core.offline.OfflineClassSession
import com.alphax.aiubportal.core.offline.OfflineHomeAction
import com.alphax.aiubportal.core.offline.OfflineHomePhase
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.GroupCaption
import com.alphax.aiubportal.ui.components.SurfaceCard
import com.alphax.aiubportal.ui.components.rememberHapticController
import com.alphax.aiubportal.ui.portal.formatStudentDisplayName
import com.alphax.aiubportal.ui.portal.formatTodayHeader
import com.alphax.aiubportal.ui.portal.nameInitials
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun OfflineHomeScreen(
    vm: PortalViewModel,
    onSignIn: () -> Unit,
    onOpenLivePortal: () -> Unit
) {
    val snapshotState by vm.offlineHomeSnapshot.collectAsState()
    val snapshot = snapshotState
    val profile by vm.profile.collectAsState()
    val homeState by vm.offlineHomeState.collectAsState()
    val pendingAction by vm.pendingActionTitle.collectAsState()
    val haptics = rememberHapticController()
    val studentId = snapshot?.studentId?.takeIf { it.isNotBlank() }
        ?: vm.preferences.pendingCachedHomeStudentId.takeIf { it.isNotBlank() }
        ?: vm.preferences.cachedProfileStudentId.takeIf { it.isNotBlank() }
        ?: vm.preferences.savedUserId
    val cachedName = vm.preferences.cachedProfileFullName.takeIf {
        it.isNotBlank() && vm.preferences.cachedProfileStudentId.equals(studentId, true)
    }
    val displayName = profile?.fullName?.takeIf { it.isNotBlank() }
        ?: snapshot?.studentName?.takeIf { it.isNotBlank() }
        ?: cachedName
        ?: "Student"
    val actions = snapshot?.actions.orEmpty().ifEmpty { defaultOfflineActions }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        "AIUB PORTAL",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "Offline Home",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        displayName.takeIf { it != "Student" }?.let(::formatStudentDisplayName) ?: "Your student Home",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (studentId.isNotBlank()) {
                        Text(
                            studentId,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        formatTodayHeader(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val avatar = profile?.avatar
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        if (avatar != null) {
                            Image(
                                avatar.asImageBitmap(),
                                contentDescription = "Profile picture",
                                modifier = Modifier.fillMaxSize().clip(CircleShape),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Text(
                                nameInitials(displayName),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.widthIn(min = 84.dp, max = 138.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            when (homeState.phase) {
                                OfflineHomePhase.SIGNING_IN, OfflineHomePhase.LOADING_HOME ->
                                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                                OfflineHomePhase.WAITING_FOR_CONNECTION ->
                                    Icon(Icons.Outlined.CloudOff, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(14.dp))
                                OfflineHomePhase.READY_TO_LOAD ->
                                    Icon(Icons.Outlined.Refresh, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                                OfflineHomePhase.FAILED ->
                                    Icon(Icons.Outlined.CloudOff, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(14.dp))
                                OfflineHomePhase.IDLE -> Unit
                            }
                            Text(
                                shortStatus(homeState.phase, snapshot, homeState.requiresManualSignIn, homeState.hasUpdateToLoad),
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor(homeState.phase),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (homeState.hasUpdateToLoad && homeState.phase != OfflineHomePhase.LOADING_HOME) {
                            TextButton(
                                onClick = { haptics.tick(); vm.loadPendingOfflineHome() },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                            ) { Text("Load", fontWeight = FontWeight.Bold) }
                        }
                        when (homeState.phase) {
                            OfflineHomePhase.READY_TO_LOAD -> if (homeState.requiresManualSignIn) TextButton(
                                onClick = { haptics.tick(); onSignIn() },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                            ) { Text("Sign in") }
                            OfflineHomePhase.FAILED -> TextButton(
                                onClick = {
                                    haptics.tick()
                                    if (homeState.requiresManualSignIn) onSignIn() else vm.retryOfflineSync()
                                },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                            ) { Text(if (homeState.requiresManualSignIn) "Sign in" else "Retry") }
                            OfflineHomePhase.IDLE -> if (snapshot == null) {
                                TextButton(onClick = { haptics.tick(); onSignIn() }, contentPadding = PaddingValues(0.dp)) {
                                    Text("Sign in")
                                }
                            } else {
                                TextButton(onClick = { haptics.tick(); vm.retryOfflineSync() }, contentPadding = PaddingValues(0.dp)) {
                                    Text("Refresh")
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }

        if (pendingAction != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.CloudOff, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                        Text(
                            pendingAction.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }
        }

        if ((homeState.phase == OfflineHomePhase.FAILED ||
                (homeState.phase == OfflineHomePhase.READY_TO_LOAD && homeState.requiresManualSignIn)) &&
            !homeState.message.isNullOrBlank()
        ) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        homeState.message.orEmpty(),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        item {
            SurfaceCard(onClick = { haptics.tick(); onOpenLivePortal() }) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.Home, "Live portal", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Open live portal", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Use your authenticated session for current portal pages",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.Outlined.ArrowForward,
                        "Open live portal",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (snapshot == null) {
            item {
                SurfaceCard {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Your Offline Home", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Sign in once to save an encrypted Home copy on this device. It will remain here while the portal is unavailable.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (homeState.message != null) {
                            Text(homeState.message.orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(onClick = { haptics.tick(); onSignIn() }) { Text("Sign in to portal") }
                    }
                }
            }
        } else {
            item {
                SurfaceCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.CloudOff, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                        Column {
                            Text("Saved Home copy", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Updated ${formatTimestamp(snapshot.fetchedAtMillis)} · actions open live pages when connected",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Quick links")
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        actions.chunked(2).forEach { rowActions ->
                            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                rowActions.forEach { action ->
                                    OfflineActionCard(
                                        action = action,
                                        modifier = Modifier.weight(1f),
                                        onClick = { haptics.tick(); vm.requestPortalAction(action) }
                                    )
                                }
                                if (rowActions.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    GroupCaption("Class schedule")
                    if (snapshot.scheduleDays.isEmpty()) {
                        SurfaceCard {
                            Text(
                                "No schedule details were included in the saved Home copy.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                            snapshot.scheduleDays.forEach { day ->
                                SurfaceCard {
                                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Text(day.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        if (day.classes.isEmpty()) {
                                            Text(
                                                day.noClassesText ?: "No class details saved for this day",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        } else {
                                            day.classes.forEach { classSession ->
                                                OfflineClassRow(classSession) {
                                                    haptics.tick()
                                                    vm.requestPortalAction(
                                                        OfflineHomeAction(
                                                            id = "class-${classSession.portalPath.hashCode()}",
                                                            title = classSession.title,
                                                            portalPath = classSession.portalPath
                                                        )
                                                    )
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

            snapshot.registrationSemester?.let { semester ->
                item {
                    SurfaceCard {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Icon(Icons.Outlined.School, null, tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Registration term", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(semester, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineActionCard(action: OfflineHomeAction, modifier: Modifier, onClick: () -> Unit) {
    val icon = actionIcon(action.title)
    SurfaceCard(modifier = modifier, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(
                action.title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun OfflineClassRow(session: OfflineClassSession, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.CalendarToday, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(session.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            val detail = listOf(session.time, session.room.takeIf { it.isNotBlank() }?.let { "Room $it" })
                .filterNotNull().filter { it.isNotBlank() }.joinToString(" · ")
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.Outlined.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun statusColor(phase: OfflineHomePhase) = when (phase) {
    OfflineHomePhase.SIGNING_IN, OfflineHomePhase.LOADING_HOME -> MaterialTheme.colorScheme.primary
    OfflineHomePhase.WAITING_FOR_CONNECTION -> MaterialTheme.colorScheme.tertiary
    OfflineHomePhase.READY_TO_LOAD -> MaterialTheme.colorScheme.primary
    OfflineHomePhase.FAILED -> MaterialTheme.colorScheme.error
    OfflineHomePhase.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun shortStatus(
    phase: OfflineHomePhase,
    snapshot: OfflineHomeSnapshot?,
    requiresManualSignIn: Boolean,
    hasUpdateToLoad: Boolean
): String = when (phase) {
    OfflineHomePhase.SIGNING_IN -> "Signing in"
    OfflineHomePhase.LOADING_HOME -> "Updating Home"
    OfflineHomePhase.WAITING_FOR_CONNECTION -> "Waiting online"
    OfflineHomePhase.READY_TO_LOAD -> if (requiresManualSignIn) "Sign-in needed · update ready" else "Update ready"
    OfflineHomePhase.FAILED -> when {
        requiresManualSignIn -> "Sign-in needed"
        hasUpdateToLoad -> "Retry or load update"
        else -> "Refresh failed"
    }
    OfflineHomePhase.IDLE -> if (snapshot == null) "Not signed in" else "Saved copy"
}

private fun formatTimestamp(millis: Long): String = runCatching {
    DateTimeFormatter.ofPattern("MMM d, h:mm a")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(millis))
}.getOrDefault("recently")

private fun actionIcon(title: String): ImageVector = when {
    title.contains("course", true) -> Icons.Outlined.MenuBook
    title.contains("registration", true) -> Icons.Outlined.Description
    title.contains("grade", true) || title.contains("curriculum", true) -> Icons.Outlined.School
    title.contains("schedule", true) -> Icons.Outlined.CalendarToday
    title.contains("financial", true) || title.contains("payment", true) || title.contains("account", true) -> Icons.Outlined.AccountBalanceWallet
    title.contains("profile", true) -> Icons.Outlined.Person
    else -> Icons.Outlined.ArrowForward
}

private val defaultOfflineActions = listOf(
    OfflineHomeAction("courses", "Courses & Results", "/Student/Course"),
    OfflineHomeAction("registration", "Registration", "/Student/Registration"),
    OfflineHomeAction("grades", "Grade Report", "/Student/GradeReport/ByCurriculum"),
    OfflineHomeAction("offered", "Offered Courses", "/Student/Section/Offered"),
    OfflineHomeAction("curriculum", "My Curriculum", "/Student/Curriculum"),
    OfflineHomeAction("financials", "Financials", "/Student/Accounts"),
    OfflineHomeAction("profile", "My Profile", "/Student/Home/Profile"),
    OfflineHomeAction("schedule", "Class Schedule", "/Student/Home/ClassSchedule")
)
