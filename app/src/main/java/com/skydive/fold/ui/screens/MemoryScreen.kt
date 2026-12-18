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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
            title = { Text("Bersihkan Ringkasan Sesi?") },
            text = { Text("Semua ringkasan lintas-sesi otomatis akan dihapus dari SQLite. Preferensi, Skills, dan Playbooks tetap aman.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearSummaries = false
                        memory.clearSessionSummaries()
                    }
                ) {
                    Text("Hapus", color = SkydiveColors.Rose)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearSummaries = false }) {
                    Text("Batal")
                }
            }
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Bersihkan Riwayat Tugas?") },
            text = { Text("Semua catatan riwayat tugas & estimasi biaya di tab Riwayat akan dihapus permanen. Preferensi dan Playbooks tetap aman.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearHistory = false
                        memory.clearHistory()
                    }
                ) {
                    Text("Hapus", color = SkydiveColors.Rose)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("Batal")
                }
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
                    text = "Memori 3-Tingkat",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Menjaga konteks tetap tajam & hemat token lintas sesi",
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
                    Triple(0, "Preferensi", SkydiveIcons.Psychology),
                    Triple(1, "Skills", SkydiveIcons.AutoAwesome),
                    Triple(2, "Playbooks", SkydiveIcons.MenuBook),
                    Triple(3, "Riwayat", SkydiveIcons.History)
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
                            text = "Tambah Preferensi Pribadi",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newFactKey,
                            onValueChange = { newFactKey = it },
                            label = { Text("Topik (mis. Gaya WA, Alamat, Nama)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newFactVal,
                            onValueChange = { newFactVal = it },
                            label = { Text("Detail yang harus diingat Skydive") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                memory.saveUserFact(newFactKey, newFactVal)
                                newFactKey = ""
                                newFactVal = ""
                            },
                            enabled = newFactKey.isNotBlank() && newFactVal.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(SkydiveIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Simpan ke Memori")
                        }
                    }
                }

                if (facts.isEmpty()) {
                    item(key = "facts_empty") {
                        MinimalCard {
                            Text(
                                text = "Belum ada preferensi tersimpan. Tambahkan preferensi di atas atau biarkan Skydive mempelajarinya otomatis saat kamu gunakan.",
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
                                        contentDescription = "Hapus",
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
                            text = "Ajarkan Skill Permanen ke Sky",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newSkillName,
                            onValueChange = { newSkillName = it },
                            label = { Text("Nama Skill (mis. Buka Arsip Story IG)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newSkillSteps,
                            onValueChange = { newSkillSteps = it },
                            label = { Text("Langkah-langkah singkat") },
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
                                label = { Text("Package (opsional)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = newSkillTriggers,
                                onValueChange = { newSkillTriggers = it },
                                label = { Text("Kata kunci") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                if (memory.saveLearnedSkill(newSkillName, newSkillSteps, newSkillPkg, newSkillTriggers)) {
                                    newSkillName = ""
                                    newSkillSteps = ""
                                    newSkillPkg = ""
                                    newSkillTriggers = ""
                                }
                            },
                            enabled = newSkillName.isNotBlank() && newSkillSteps.isNotBlank(),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(SkydiveIcons.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Simpan Skill Permanen")
                        }
                    }
                }

                if (skills.isEmpty()) {
                    item(key = "skills_empty") {
                        MinimalCard {
                            Text(
                                text = "Belum ada skill permanen tersimpan. Ajari Sky lewat suara (\"simpan skill ini\") atau tambahkan langsung di atas — 0% lemot meski ratusan skill!",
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
                                        if (sk.triggerKeywords.isNotBlank()) add("kata kunci: ${sk.triggerKeywords}")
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
                                        contentDescription = "Hapus Skill",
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
                                text = "Belum ada Playbook UI aplikasi tersimpan.",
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
                                        contentDescription = "Hapus Playbook",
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
                                    text = "Otak Sementara (Catatan 1 Jam)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = SkydiveColors.Sky
                                )
                                TextButton(
                                    onClick = {
                                        memory.clearWorkingNotes()
                                        workingNotesVersion++
                                    }
                                ) {
                                    Text("Bersihkan", color = SkydiveColors.Rose, fontSize = 12.sp)
                                }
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
                                text = "Ringkasan Sesi Otomatis (${sessionSummaries.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            TextButton(onClick = { confirmClearSummaries = true }) {
                                Text("Bersihkan Ringkasan", color = SkydiveColors.Rose, fontSize = 12.sp)
                            }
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
                                text = "Riwayat Tugas",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            TextButton(onClick = { confirmClearHistory = true }) {
                                Text("Bersihkan Riwayat")
                            }
                        }
                    }
                }
                if (history.isEmpty() && sessionSummaries.isEmpty()) {
                    item(key = "history_empty") {
                        MinimalCard {
                            Text(
                                text = "Belum ada riwayat tugas atau ringkasan sesi. Setiap aksi & ringkasan sesi Sky akan tampil rapi di sini.",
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
                                    text = "${rec.stepsCount} langkah · ${String.format(Locale.US, "%.2fs", rec.totalLatencyMs / 1000f)} · ${formatIdrEstimate(rec.estimatedCostUsd)}",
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
