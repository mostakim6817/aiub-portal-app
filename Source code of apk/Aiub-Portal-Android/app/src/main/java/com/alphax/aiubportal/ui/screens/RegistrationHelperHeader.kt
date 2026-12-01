package com.alphax.aiubportal.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alphax.aiubportal.core.registration.RegistrationHelperExecutionState

@Composable
internal fun RegistrationHelperHeader(
    state: RegistrationHelperExecutionState,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val container = if (state.running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val content = if (state.running) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(container.copy(alpha = 0.72f))
            .padding(start = 9.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (state.running) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = "Registration Helper status",
            tint = if (state.running) MaterialTheme.colorScheme.primary else content,
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                .padding(5.dp)
        )
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                if (state.running) "Registration Helper · Running" else "Registration Helper",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                state.status.ifBlank { "Ready. Open Registration, then tap Start." },
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (state.progress.isNotBlank()) {
            Text(
                state.progress,
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.78f),
                maxLines = 1
            )
            Spacer(Modifier.size(2.dp))
        }
        TextButton(
            onClick = onStart,
            enabled = !state.running,
            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp)
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
            Text("Start", maxLines = 1)
        }
        TextButton(
            onClick = onStop,
            enabled = state.running,
            contentPadding = PaddingValues(horizontal = 7.dp, vertical = 0.dp)
        ) {
            Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
            Text("Stop", maxLines = 1)
        }
    }
}
