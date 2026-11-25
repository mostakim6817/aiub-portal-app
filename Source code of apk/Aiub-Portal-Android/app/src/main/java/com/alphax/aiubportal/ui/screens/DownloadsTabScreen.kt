package com.alphax.aiubportal.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alphax.aiubportal.core.model.DownloadEntry
import com.alphax.aiubportal.core.model.DownloadPhase
import com.alphax.aiubportal.downloads.DownloadForegroundService
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.PortalViewModel
import com.alphax.aiubportal.ui.components.AnimatedProgressBar
import com.alphax.aiubportal.ui.components.EmptyListPlaceholder
import com.alphax.aiubportal.ui.components.StaggeredAppear
import com.alphax.aiubportal.ui.components.SurfaceCard
import com.alphax.aiubportal.ui.components.rememberHapticController

@Composable
fun DownloadsTabScreen(vm: PortalViewModel) {
    val entries by DownloadRepository.entries.collectAsState()
    val haptics = rememberHapticController()

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Files", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                Text(
                    "Saved to your phone's Downloads folder",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (entries.any { it.phase == DownloadPhase.COMPLETED || it.phase == DownloadPhase.FAILED || it.phase == DownloadPhase.CANCELLED }) {
                TextButton(onClick = {
                    haptics.click()
                    DownloadRepository.clearInactive()
                    vm.showMessage("Cleared finished downloads")
                }) { Text("Clear") }
            }
        }

        if (entries.isEmpty()) {
            EmptyListPlaceholder("Nothing here yet. Download teacher notes from any section.", Icons.Outlined.Folder)
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(entries.size) { index ->
                    StaggeredAppear(index.coerceAtMost(6)) {
                        DownloadEntryCard(entries[index], vm)
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun DownloadEntryCard(entry: DownloadEntry, vm: PortalViewModel) {
    val context = LocalContext.current
    val haptics = rememberHapticController()
    val inProgress = entry.phase == DownloadPhase.ACTIVE || entry.phase == DownloadPhase.QUEUED

    SurfaceCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PhaseBadge(entry.phase)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        when (entry.phase) {
                            DownloadPhase.ACTIVE, DownloadPhase.QUEUED ->
                                if (entry.totalSize > 0L) {
                                    "${DownloadForegroundService.formatByteSize(entry.receivedBytes)} / ${DownloadForegroundService.formatByteSize(entry.totalSize)}"
                                } else {
                                    DownloadForegroundService.formatByteSize(entry.receivedBytes)
                                }
                            DownloadPhase.COMPLETED -> DownloadForegroundService.formatByteSize(entry.totalSize)
                            DownloadPhase.FAILED -> entry.failureReason ?: "Failed"
                            DownloadPhase.CANCELLED -> "Cancelled"
                            DownloadPhase.PAUSED -> "Paused"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.phase == DownloadPhase.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                when (entry.phase) {
                    DownloadPhase.ACTIVE, DownloadPhase.QUEUED -> IconButton(
                        onClick = { haptics.tick(); DownloadRepository.cancelTask(entry.id) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.Cancel, "Cancel", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                    DownloadPhase.COMPLETED -> {
                        IconButton(
                            onClick = {
                                haptics.tick()
                                val intent = DownloadRepository.buildOpenIntent(entry)
                                if (intent != null) {
                                    runCatching { context.startActivity(intent) }
                                        .onFailure { vm.showMessage("No app can open this file") }
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.OpenInNew, "Open", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = {
                                haptics.tick()
                                DownloadRepository.buildShareIntent(entry)?.let { share ->
                                    runCatching { context.startActivity(share) }
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Share, "Share", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                        }
                    }
                    DownloadPhase.FAILED, DownloadPhase.CANCELLED -> IconButton(
                        onClick = { haptics.tick(); DownloadRepository.retryTask(entry.id) },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Default.Refresh, "Retry", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    }
                    else -> Unit
                }

                if (!inProgress) {
                    IconButton(onClick = { haptics.tick(); DownloadRepository.removeEntry(entry.id) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Delete, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
            if (inProgress) {
                Spacer(Modifier.height(10.dp))
                AnimatedProgressBar(if (entry.totalSize > 0L) entry.fraction else 0.35f)
            }
        }
    }
}

@Composable
private fun PhaseBadge(phase: DownloadPhase) {
    val tint by animateColorAsState(
        targetValue = when (phase) {
            DownloadPhase.COMPLETED, DownloadPhase.ACTIVE, DownloadPhase.QUEUED -> MaterialTheme.colorScheme.primary
            DownloadPhase.FAILED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.outline
        },
        label = "phaseTint"
    )
    val icon = when (phase) {
        DownloadPhase.COMPLETED -> Icons.Default.DownloadDone
        DownloadPhase.FAILED -> Icons.Default.ErrorOutline
        DownloadPhase.CANCELLED -> Icons.Default.Close
        else -> Icons.Default.Download
    }
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
    }
}
