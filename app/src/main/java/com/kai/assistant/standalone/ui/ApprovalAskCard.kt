package com.kai.assistant.standalone.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kai.assistant.standalone.evolution.PendingAsk
import com.kai.assistant.standalone.evolution.PermissionLadderPolicy
import com.kai.assistant.standalone.evolution.permissionLadder
import kotlinx.coroutines.launch

/**
 * Compose card for 10-minute PermissionLadder ASK approvals.
 * Allow → allow_once for another 10 minutes; Deny → sticky deny for the ask id.
 */
@Composable
fun ApprovalAskCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ladder = remember { permissionLadder(context) }
    var pending by remember { mutableStateOf<List<PendingAsk>>(emptyList()) }
    var note by remember { mutableStateOf("") }

    suspend fun refresh() {
        pending = ladder.pending()
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    if (pending.isEmpty() && note.isBlank()) {
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Approvals (10 min)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Ask TTL ${PermissionLadderPolicy.ASK_TTL_MS / 60_000} minutes. Deny always wins over ask/notify/auto.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        pending.forEach { ask ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(ask.prompt.ifBlank { ask.actionKey }, style = MaterialTheme.typography.bodyLarge)
                Text(
                    ask.actionKey,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                ladder.approve(ask.id)
                                note = "Allowed once: ${ask.actionKey}"
                                refresh()
                            }
                        },
                    ) { Text("Allow 10m") }
                    TextButton(
                        onClick = {
                            scope.launch {
                                ladder.deny(ask.id)
                                note = "Denied: ${ask.actionKey}"
                                refresh()
                            }
                        },
                    ) { Text("Deny") }
                }
            }
        }
        if (note.isNotBlank()) {
            Text(note, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
