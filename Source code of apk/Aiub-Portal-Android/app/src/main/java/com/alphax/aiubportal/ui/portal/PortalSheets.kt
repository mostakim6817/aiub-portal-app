package com.alphax.aiubportal.ui.portal

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alphax.aiubportal.R
import com.alphax.aiubportal.core.model.NoticeEntry
import com.alphax.aiubportal.core.model.StudentProfile
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.ui.components.rememberHapticController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PortalMenuDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    canBack: Boolean,
    canFwd: Boolean,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onRefresh: () -> Unit,
    onFwd: () -> Unit,
    onOpenBrowser: () -> Unit,
    onSignOut: () -> Unit
) {
    val haptics = rememberHapticController()
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("Portal home") },
            leadingIcon = { Icon(Icons.Default.Home, null, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); haptics.tick(); onHome() }
        )
        DropdownMenuItem(
            text = { Text("Refresh page") },
            leadingIcon = { Icon(Icons.Default.Refresh, null, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); haptics.tick(); onRefresh() }
        )
        DropdownMenuItem(
            text = { Text("Go back") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(20.dp)) },
            enabled = canBack,
            onClick = { onDismiss(); haptics.tick(); onBack() }
        )
        DropdownMenuItem(
            text = { Text("Forward") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(20.dp)) },
            enabled = canFwd,
            onClick = { onDismiss(); haptics.tick(); onFwd() }
        )
        DropdownMenuItem(
            text = { Text("Open in browser") },
            leadingIcon = { Icon(Icons.Default.OpenInBrowser, null, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); haptics.tick(); onOpenBrowser() }
        )
        DropdownMenuItem(
            text = { Text("Log out", color = MaterialTheme.colorScheme.error) },
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.Logout, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            },
            onClick = { onDismiss(); haptics.click(); onSignOut() }
        )
    }
}

@Composable
fun NoticesBottomSheet(
    notices: List<NoticeEntry>,
    preferences: AppPreferences,
    syncVersion: Int,
    onMarkAllRead: () -> Unit,
    onClearAll: () -> Unit,
    onSelectNotice: (NoticeEntry) -> Unit,
    onViewArchive: () -> Unit
) {
    val (readSet, clearedSet) = remember(notices, syncVersion) { preferences.loadNoticeStateSets() }
    val visibleList = remember(notices, readSet, clearedSet) {
        notices.take(15).filterNot { clearedSet.contains(it.canonicalId) }
    }
    val unreadCount = remember(visibleList, readSet) {
        visibleList.count { !readSet.contains(it.canonicalId) }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AIUB Notices", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                val pillColor = if (unreadCount > 0) MaterialTheme.colorScheme.error else Color(0xFF10B981)
                Box(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(pillColor.copy(alpha = 0.14f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        when {
                            unreadCount > 0 -> "$unreadCount unread"
                            visibleList.isNotEmpty() -> "All read"
                            else -> "Caught up"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = pillColor
                    )
                }
            }
            TextButton(onClick = onViewArchive) { Text("See all →", fontWeight = FontWeight.SemiBold) }
        }

        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onMarkAllRead,
                enabled = unreadCount > 0,
                modifier = Modifier.weight(1f).height(36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(Icons.Default.DoneAll, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Read all", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onClearAll,
                enabled = visibleList.isNotEmpty(),
                modifier = Modifier.weight(1f).height(36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(6.dp))

        if (visibleList.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (notices.isNotEmpty())
                        "Notification panel cleared. Any new notices will appear here automatically."
                    else
                        "Fetching notices from aiub.edu… Tap \"See all →\" to browse all notices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visibleList.size, key = { visibleList[it].canonicalId }) { i ->
                    val notice = visibleList[i]
                    val unread = !readSet.contains(notice.canonicalId)
                    val cardBg = if (unread) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(cardBg)
                            .clickable { onSelectNotice(notice) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .alpha(if (unread) 1f else 0.76f)
                    ) {
                        Text(
                            notice.headline,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(notice.publishedDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (unread) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                                    Text("Unread", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                }
                            } else {
                                Text("✓ Read", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PortalLoadingPlaceholder(darkTheme: Boolean) {
    val bg = if (darkTheme) Color(PortalWebSession.DARK_SURFACE_HEX) else MaterialTheme.colorScheme.background
    val bar = if (darkTheme) Color(0xFF1A2231) else MaterialTheme.colorScheme.surfaceVariant
    val captionColor = if (darkTheme) Color(0xFFB7C2D2) else MaterialTheme.colorScheme.onSurfaceVariant

    val transition = rememberInfiniteTransition(label = "portalLoader")
    val iconScale by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "crestScale"
    )
    val shimmerAlpha by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "shimmerAlpha"
    )

    Column(
        Modifier.fillMaxSize().background(bg).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(painterResource(R.drawable.aiub_logo), "AIUB", modifier = Modifier.size((72 * iconScale).dp))
        Spacer(Modifier.height(18.dp))
        Text("Loading your portal…", style = MaterialTheme.typography.bodyMedium, color = captionColor)
        Spacer(Modifier.height(28.dp))
        Column(Modifier.fillMaxWidth().alpha(shimmerAlpha), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(14.dp)).background(bar))
            Box(Modifier.fillMaxWidth(0.85f).height(16.dp).clip(RoundedCornerShape(8.dp)).background(bar))
            Box(Modifier.fillMaxWidth(0.65f).height(16.dp).clip(RoundedCornerShape(8.dp)).background(bar))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(90.dp).clip(RoundedCornerShape(14.dp)).background(bar))
        }
    }
}

@Composable
fun StudentProfileSheet(profile: StudentProfile?) {
    val formattedName = formatStudentDisplayName(profile?.fullName)
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                val photo = profile?.avatar
                if (photo != null) {
                    Image(photo.asImageBitmap(), "Profile photo", modifier = Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                } else {
                    Text(nameInitials(formattedName), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(formattedName, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                Text("AIUB Portal profile", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(18.dp))
        when {
            profile == null -> Text("Loading profile…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            profile.attributes.isEmpty() -> Text("Profile details are not available right now.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(profile.attributes.size) { i ->
                    val (label, value) = profile.attributes[i]
                    Row(Modifier.fillMaxWidth()) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.42f))
                        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.58f))
                    }
                }
            }
        }
    }
}

fun formatTodayHeader(): String =
    SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())

fun formatStudentDisplayName(rawName: String?): String {
    val trimmed = rawName?.trim().orEmpty()
    if (trimmed.isEmpty()) return "Student"
    val reordered = if (trimmed.contains(",")) {
        val parts = trimmed.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2) (parts.drop(1) + parts.first()).joinToString(" ") else trimmed
    } else trimmed
    return reordered.lowercase()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ") { word -> word.replaceFirstChar { it.uppercaseChar() } }
        .ifEmpty { "Student" }
}

fun nameInitials(displayName: String): String =
    displayName.split(" ").filter { it.isNotBlank() }.take(2)
        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
        .joinToString("").ifEmpty { "S" }
