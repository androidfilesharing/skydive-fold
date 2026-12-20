package com.skydive.fold.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.SkydiveButtonLabel
import com.skydive.fold.ui.components.SkydiveFilledButton
import com.skydive.fold.ui.components.SkydiveTextButton
import com.skydive.fold.ui.components.TierPill
import com.skydive.fold.ui.components.formatIdrEstimate
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons
import java.util.Locale

@Composable
fun MemoryScreen(isExpandedScreen: Boolean) {
    val memory = SkydiveApp.instance.memoryManager
    val facts by memory.facts.collectAsState()
    val skills by memory.skills.collectAsState()
    val playbooks by memory.playbooks.collectAsState()
    val history by memory.history.collectAsState()
    val sessionSummaries by memory.sessionSummaries.collectAsState()
    val ext = LocalSkydiveColors.current

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var newFactKey by rememberSaveable { mutableStateOf("") }
    var newFactVal by rememberSaveable { mutableStateOf("") }
    var newSkillName by rememberSaveable { mutableStateOf("") }
    var newSkillPkg by rememberSaveable { mutableStateOf("") }
    var newSkillSteps by rememberSaveable { mutableStateOf("") }
    var newSkillTriggers by rememberSaveable { mutableStateOf("") }
    var workingNotesVersion by remember { mutableIntStateOf(0) }
    val activeNotes = remember(workingNotesVersion, selectedTab) {
        memory.snapshotWorkingNotes()
    }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmClearSummaries by remember { mutableStateOf(false) }

    if (confirmClearSummaries) {
        AlertDialog(
            onDismissRequest = { confirmClearSummaries = false },
            title = { Text("Clear session summaries?") },
            text = { Text("All automatic cross-session summaries will be deleted. Preferences, skills, and playbooks stay intact.") },
            confirmButton = {
                SkydiveTextButton(
                    label = "Delete",
                    onClick = {
                        confirmClearSummaries = false
                        memory.clearSessionSummaries()
                    },
                    color = SkydiveColors.Rose
                )
            },
            dismissButton = {
                SkydiveTextButton(label = "Cancel", onClick = { confirmClearSummaries = false })
            }
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear task history?") },
            text = { Text("All task history and cost estimates will be permanently deleted. Preferences and playbooks stay intact.") },
            confirmButton = {
                SkydiveTextButton(
                    label = "Delete",
                    onClick = {
                        confirmClearHistory = false
                        memory.clearHistory()
                    },
                    color = SkydiveColors.Rose
                )
            },
            dismissButton = {
                SkydiveTextButton(label = "Cancel", onClick = { confirmClearHistory = false })
            }
        )
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(
            horizontal = if (isExpandedScreen) 28.dp else 18.dp,
            vertical = 16.dp
        ),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "header") {
            Column {
                Text(
                    text = "Three-tier memory",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Keeps context sharp and token-efficient across sessions",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.textSecondary
                )
            }
        }

        item(key = "tabs") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                listOf(
                    Triple(0, "Preferences", SkydiveIcons.Psychology),
                    Triple(1, "Skills", SkydiveIcons.AutoAwesome),
                    Triple(2, "Playbooks", SkydiveIcons.MenuBook),
                    Triple(3, "History", SkydiveIcons.History)
                ).forEach { (idx, title, icon) ->
                    val active = selectedTab == idx
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                            .border(
                                width = if (active) 1.dp else 0.dp,
                                color = if (active) ext.border else Color.Transparent,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { selectedTab = idx }
                            .padding(vertical = 10.dp, horizontal = 2.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (active) MaterialTheme.colorScheme.primary else ext.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = title,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) MaterialTheme.colorScheme.onSurface else ext.textSecondary
                        )
                    }
                }
            }
        }

        when (selectedTab) {
            0 -> {
                item(key = "add_fact") {
                    MinimalCard {
                        Text(
                            text = "Add a personal preference",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newFactKey,
                            onValueChange = { newFactKey = it },
                            label = { Text("Topic (e.g. chat style, address, name)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newFactVal,
                            onValueChange = { newFactVal = it },
                            label = { Text("Detail Skydive should remember") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        SkydiveFilledButton(
                            onClick = {
                                memory.saveUserFact(newFactKey, newFactVal)
                                newFactKey = ""
                                newFactVal = ""
                            },
                            enabled = newFactKey.isNotBlank() && newFactVal.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(SkydiveIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            SkydiveButtonLabel("Save to memory")
                        }
                    }
                }

                if (facts.isEmpty()) {
                    item(key = "facts_empty") {
                        MinimalCard {
                            Text(
                                text = "No preferences saved yet. Add one above or let Skydive learn as you use it.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary
                            )
                        }
                    }
                } else {
                    items(facts, key = { "fact_${it.id}_${it.key}" }) { fact ->
                        MinimalCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fact.key,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = fact.value,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                IconButton(onClick = { memory.deleteUserFact(fact.id) }) {
                                    Icon(
                                        imageVector = SkydiveIcons.DeleteOutline,
                                        contentDescription = "Delete",
                                        tint = ext.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                item(key = "add_skill") {
                    MinimalCard {
                        Text(
                            text = "Teach Sky a permanent skill",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newSkillName,
                            onValueChange = { newSkillName = it },
                            label = { Text("Skill name (e.g. Open Instagram Story archive)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newSkillSteps,
                            onValueChange = { newSkillSteps = it },
                            label = { Text("Short steps") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = newSkillPkg,
                                onValueChange = { newSkillPkg = it },
                                label = { Text("Package (optional)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = newSkillTriggers,
                                onValueChange = { newSkillTriggers = it },
                                label = { Text("Keywords") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        SkydiveFilledButton(
                            onClick = {
                                if (memory.saveLearnedSkill(newSkillName, newSkillSteps, newSkillPkg, newSkillTriggers)) {
                                    newSkillName = ""
                                    newSkillSteps = ""
                                    newSkillPkg = ""
                                    newSkillTriggers = ""
                                }
                            },
                            enabled = newSkillName.isNotBlank() && newSkillSteps.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(SkydiveIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            SkydiveButtonLabel("Save permanent skill")
                        }
                    }
                }

                if (skills.isEmpty()) {
                    item(key = "skills_empty") {
                        MinimalCard {
                            Text(
                                text = "No permanent skills saved yet. Teach Sky by voice (\"save this skill\") or add one above.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary
                            )
                        }
                    }
                } else {
                    items(skills, key = { "skill_${it.id}_${it.name}" }) { sk ->
                        MinimalCard {
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = sk.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    val meta = buildList {
                                        if (sk.appPackage.isNotBlank()) add(sk.appPackage.substringAfterLast('.'))
                                        if (sk.triggerKeywords.isNotBlank()) add("keywords: ${sk.triggerKeywords}")
                                    }.joinToString(" · ")
                                    if (meta.isNotBlank()) {
                                        Text(
                                            text = meta,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = ext.textSecondary
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = sk.steps,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                IconButton(onClick = { memory.deleteLearnedSkill(sk.id) }) {
                                    Icon(
                                        imageVector = SkydiveIcons.DeleteOutline,
                                        contentDescription = "Delete skill",
                                        tint = ext.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                if (playbooks.isEmpty()) {
                    item(key = "playbooks_empty") {
                        MinimalCard {
                            Text(
                                text = "No app UI playbooks saved yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary
                            )
                        }
                    }
                } else {
                    items(playbooks, key = { "pb_${it.packageName}" }) { pb ->
                        MinimalCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pb.appLabel,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = pb.packageName,
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = ext.textSecondary
                                    )
                                }
                                IconButton(onClick = { memory.deleteAppPlaybook(pb.packageName) }) {
                                    Icon(
                                        imageVector = SkydiveIcons.DeleteOutline,
                                        contentDescription = "Delete playbook",
                                        tint = ext.textSecondary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = pb.notes,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary
                            )
                        }
                    }
                }
            }

            3 -> {
                if (activeNotes.isNotEmpty()) {
                    item(key = "working_notes_card") {
                        MinimalCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Working notes (1 hour)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SkydiveColors.Sky
                                )
                                SkydiveTextButton(
                                    label = "Clear",
                                    onClick = {
                                        memory.clearWorkingNotes()
                                        workingNotesVersion++
                                    },
                                    fontSize = 12.sp,
                                    color = SkydiveColors.Rose
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            activeNotes.forEach { (k, v) ->
                                Text(
                                    text = "• $k: $v",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.5.sp
                                )
                            }
                        }
                    }
                }

                if (sessionSummaries.isNotEmpty()) {
                    item(key = "session_summaries_header") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Automatic session summaries (${sessionSummaries.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            SkydiveTextButton(
                                label = "Clear summaries",
                                onClick = { confirmClearSummaries = true },
                                fontSize = 12.sp,
                                color = SkydiveColors.Rose
                            )
                        }
                    }
                    items(sessionSummaries, key = { "sum_${it.id}_${it.createdAtMs}" }) { sum ->
                        MinimalCard {
                            if (sum.appsUsed.isNotBlank()) {
                                Text(
                                    text = "App: ${sum.appsUsed}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = SkydiveColors.Violet
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                            }
                            Text(
                                text = sum.summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                if (history.isNotEmpty()) {
                    item(key = "clear_history_btn") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Task history",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            SkydiveTextButton(
                                label = "Clear history",
                                onClick = { confirmClearHistory = true }
                            )
                        }
                    }
                }
                if (history.isEmpty() && sessionSummaries.isEmpty()) {
                    item(key = "history_empty") {
                        MinimalCard {
                            Text(
                                text = "No task history or session summaries yet. Sky actions and summaries will appear here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary
                            )
                        }
                    }
                } else {
                    items(history, key = { "hist_${it.id}_${it.createdAtMs}" }) { rec ->
                        MinimalCard {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                TierPill(rec.dominantTier)
                                Text(
                                    text = "${rec.stepsCount} steps · ${String.format(Locale.US, "%.2fs", rec.totalLatencyMs / 1000f)} · ${formatIdrEstimate(rec.estimatedCostUsd)}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = ext.textSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = rec.goal,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = rec.status,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ext.textSecondary,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
