package com.alphax.aiubportal.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.util.Base64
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.alphax.aiubportal.core.offline.CourseScheduleItem
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.portal.NoticeAndPdfViewer
import com.alphax.aiubportal.ui.portal.NoticesBottomSheet
import com.alphax.aiubportal.ui.portal.PortalWebSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineHomeScreen(
    vm: PortalViewModel,
    snapshot: OfflineHomeSnapshot,
    darkTheme: Boolean,
    onConnect: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    var today by remember { mutableStateOf(LocalDate.now(ZoneId.systemDefault())) }
    var confirmSignOut by remember { mutableStateOf(false) }
    val profile by vm.profile.collectAsState()
    val noticeFeed by PortalWebSession.noticeFeed.collectAsState()
    val unreadNotices by PortalWebSession.unreadNoticeCount.collectAsState()
    val noticeSyncTick by PortalWebSession.noticeSyncCounter.collectAsState()
    val openNotice by PortalWebSession.openNoticeOverlay.collectAsState()
    var noticesModalOpen by remember { mutableStateOf(false) }
    val displayName = profile?.fullName?.takeIf { it.isNotBlank() } ?: snapshot.studentName
    val photo = remember(snapshot.avatarJpegBase64) {
        snapshot.avatarJpegBase64?.let { encoded ->
            runCatching {
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
    }

    DisposableEffect(context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                today = LocalDate.now(ZoneId.systemDefault())
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            val zone = ZoneId.systemDefault()
            val now = ZonedDateTime.now(zone)
            today = now.toLocalDate()
            val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
            val waitMillis = Duration.between(now, nextMidnight).toMillis().coerceAtLeast(1_000L)
            delay(waitMillis + 100L)
        }
    }

    val tomorrow = today.plusDays(1)
    val todayClasses = remember(snapshot, today) { snapshot.classesFor(today) }
    val tomorrowClasses = remember(snapshot, tomorrow) { snapshot.classesFor(tomorrow) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    today.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.getDefault())),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = {
                    if (!vm.openAiubNoticesPage()) {
                        noticesModalOpen = true
                    }
                }
            ) {
                BadgedBox(
                    badge = {
                        if (unreadNotices > 0) {
                            Badge(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White) {
                                Text(if (unreadNotices > 99) "99+" else unreadNotices.toString())
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.Notifications, contentDescription = "AIUB Notices")
                }
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (photo != null) {
                    Image(
                        photo.asImageBitmap(),
                        contentDescription = "Profile photo",
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text(
                        initials(displayName),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            IconButton(onClick = { confirmSignOut = true }) {
                Icon(Icons.Default.Logout, contentDescription = "Sign out and clear offline data")
            }
        }

        Spacer(Modifier.height(14.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("Cached Home", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Last synced ${formatLastSync(snapshot.lastSyncedAtMillis)} · schedule may be out of date",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onConnect,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("Connect to live portal", fontWeight = FontWeight.SemiBold)
        }

        Spacer(Modifier.height(18.dp))
        Text("Class Schedule", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        ScheduleDayCard(
            title = "Today",
            date = today,
            classes = todayClasses
        )
        Spacer(Modifier.height(10.dp))
        ScheduleDayCard(
            title = "Tomorrow",
            date = tomorrow,
            classes = tomorrowClasses
        )
        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))
        Text(
            "This schedule is your last saved copy. Connect to the live portal to refresh it and use portal actions.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out and clear offline data?") },
            text = { Text("Your cached profile and class schedule will be removed. You will need to sign in again to create a new offline copy.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    onSignOut()
                }) { Text("Sign out") }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") }
            }
        )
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
                onMarkAllRead = { PortalWebSession.markAllNoticesRead() },
                onClearAll = { PortalWebSession.clearNoticeTray() },
                onSelectNotice = { entry ->
                    PortalWebSession.markNoticeRead(entry.canonicalId)
                    if (vm.openAiubNotice(entry.linkUrl, entry.headline)) {
                        noticesModalOpen = false
                    } else {
                        vm.showMessage("You are offline. Your saved notices remain available here.")
                    }
                },
                onViewArchive = {
                    if (vm.openAiubNoticesPage()) {
                        noticesModalOpen = false
                    } else {
                        vm.showMessage("AIUB Notices are unavailable offline. Your saved notices remain available here.")
                    }
                }
            )
        }
    }

    val currentNotice = openNotice
    if (currentNotice != null) {
        NoticeAndPdfViewer(
            initialUrl = currentNotice.first,
            initialTitle = currentNotice.second,
            darkTheme = darkTheme,
            onMarkRead = { PortalWebSession.markNoticeRead(it) },
            onClose = { PortalWebSession.dismissNoticeOverlay() }
        )
    }
}

@Composable
private fun ScheduleDayCard(title: String, date: LocalDate, classes: List<CourseScheduleItem>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(
                "$title · ${date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            if (classes.isEmpty()) {
                Text("No class scheduled", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                classes.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(
                            Modifier.padding(vertical = 10.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                        )
                    }
                    ScheduleClassRow(item)
                }
            }
        }
    }
}

@Composable
private fun ScheduleClassRow(item: CourseScheduleItem) {
    Column(Modifier.fillMaxWidth()) {
        Text(item.courseName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(6.dp))
            Text(
                "${formatClockTime(item.startMinute)} – ${formatClockTime(item.endMinute)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.room.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(item.room, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun formatClockTime(minuteOfDay: Int): String {
    val time = LocalTime.of((minuteOfDay / 60) % 24, minuteOfDay % 60)
    return time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault()))
}

private fun formatLastSync(timestamp: Long): String {
    if (timestamp <= 0L) return "unknown time"
    return java.text.SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(timestamp))
}

private fun initials(name: String): String = name.trim().split(Regex("\\s+")).take(2)
    .mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString("").ifBlank { "S" }
