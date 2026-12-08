package com.kai.assistant.standalone.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.kai.assistant.standalone.evolution.forge.SkillForge
import com.kai.assistant.standalone.evolution.forge.SkillPackage
import com.kai.assistant.standalone.evolution.forge.SkillRegistry
import com.kai.assistant.standalone.evolution.forge.SeedSkills
import com.kai.assistant.standalone.evolution.permissionLadder
import com.kai.assistant.standalone.BrainResponse
import com.kai.assistant.standalone.LlmBrain
import com.kai.assistant.standalone.BrainRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ultimate Hub section: Learned Skills & Approvals.
 * Lists promoted skills under filesDir/kai_skills and pending PermissionLadder asks.
 */
@Composable
fun LearnedSkillsCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry = remember { SkillRegistry.create(context) }
    val ladder = remember { permissionLadder(context) }

    var skills by remember { mutableStateOf<List<SkillPackage>>(emptyList()) }
    var pending by remember { mutableStateOf<List<PendingAsk>>(emptyList()) }
    var note by remember { mutableStateOf("") }

    suspend fun refresh() {
        withContext(Dispatchers.IO) {
            registry.seedIfMissing()
            skills = registry.reloadAll()
        }
        pending = ladder.pending()
    }

    LaunchedEffect(Unit) {
        refresh()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Learned Skills & Approvals", style = MaterialTheme.typography.titleMedium)
        Text(
            "Personal skills in kai_skills/. Seeds: unit-emi-calculator, json-csv-summarizer. " +
                "Never touches kai_books / biz_*.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (skills.isEmpty()) {
            Text("No promoted skills yet.", style = MaterialTheme.typography.bodyMedium)
        } else {
            skills.forEach { skill ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(skill.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${skill.slug} · v${skill.version} · ${skill.status}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        OutlinedButton(
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val forge = SkillForge(
                            brain = object : LlmBrain {
                                override val id = "noop"
                                override suspend fun generate(request: BrainRequest): BrainResponse =
                                    BrainResponse("", false, "local seed path")
                            },
                            registry = registry,
                        )
                        for (seed in SeedSkills.ALL) {
                            forge.forgeLocal(seed)
                        }
                        registry.seedIfMissing()
                    }
                    note = "Seed skills promoted (${SeedSkills.ALL.size})"
                    refresh()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Reseed / promote starter skills") }

        Text(
            "Approvals (ask TTL ${PermissionLadderPolicy.ASK_TTL_MS / 60_000} min)",
            style = MaterialTheme.typography.titleSmall,
        )
        if (pending.isEmpty()) {
            Text("No pending asks.", style = MaterialTheme.typography.bodySmall)
        } else {
            pending.forEach { ask ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        }

        if (note.isNotBlank()) {
            Text(note, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
