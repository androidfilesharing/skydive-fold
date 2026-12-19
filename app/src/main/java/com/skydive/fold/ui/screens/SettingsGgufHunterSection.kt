package com.skydive.fold.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.llm.DeviceHardwareProfiler
import com.skydive.fold.core.llm.DeviceHardwareSnapshot
import com.skydive.fold.core.llm.GgufDownloadProgress
import com.skydive.fold.core.llm.GgufFitRating
import com.skydive.fold.core.llm.GgufFitScorer
import com.skydive.fold.core.llm.GgufHunterCatalog
import com.skydive.fold.core.llm.GgufHunterFilter
import com.skydive.fold.core.llm.GgufModelDownloader
import com.skydive.fold.core.llm.HfGgufFile
import com.skydive.fold.core.llm.HfModelSummary
import com.skydive.fold.core.llm.HuggingFaceGgufClient
import com.skydive.fold.core.llm.ImportedGguf
import com.skydive.fold.core.llm.LocalGgufModelStore
import com.skydive.fold.core.llm.LocalGgufRuntime
import com.skydive.fold.core.llm.LocalGgufSettings
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsGgufHunterSection(
    onStatus: (Boolean?, String) -> Unit
) {
    val ctx = LocalContext.current
    val store = SkydiveApp.instance.configStore
    val ext = LocalSkydiveColors.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<DeviceHardwareSnapshot?>(null) }
    var filter by remember { mutableStateOf(GgufHunterFilter.BEST_FIT) }
    var query by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<HfModelSummary>>(emptyList()) }
    var expandedRepo by remember { mutableStateOf<String?>(null) }
    var repoFiles by remember { mutableStateOf<List<HfGgufFile>>(emptyList()) }
    var downloaded by remember { mutableStateOf<List<ImportedGguf>>(emptyList()) }
    var progress by remember { mutableStateOf<GgufDownloadProgress?>(null) }
    var downloader by remember { mutableStateOf<GgufModelDownloader?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun refreshDownloaded() {
        downloaded = LocalGgufModelStore.listDownloaded(ctx)
        snapshot = DeviceHardwareProfiler.profile(ctx)
    }

    LaunchedEffect(Unit) { refreshDownloaded() }

    val hardware = snapshot
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "GGUF Model Hunter",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "Find, rank, and download models that fit this phone. Search uses the public Hugging Face catalog.",
            fontSize = 12.sp,
            color = ext.textSecondary
        )

        if (hardware != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("This device", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "RAM ${DeviceHardwareProfiler.formatGb(hardware.totalRamBytes)} total · ${DeviceHardwareProfiler.formatGb(hardware.availableRamBytes)} free",
                    fontSize = 12.sp,
                    color = ext.textSecondary
                )
                Text(
                    "CPU ${hardware.cpuCores} cores · ${hardware.primaryAbi}",
                    fontSize = 12.sp,
                    color = ext.textSecondary
                )
                Text(
                    "Storage ${LocalGgufSettings.formatSize(hardware.freeStorageBytes)} free · budget ${DeviceHardwareProfiler.formatGb(hardware.inferenceBudgetBytes)}",
                    fontSize = 12.sp,
                    color = ext.textSecondary
                )
                Text(
                    "Recommended: ${hardware.recommendedTier}",
                    fontSize = 12.sp,
                    color = SkydiveColors.Emerald
                )
            }
        }

        Text("Recommended for This Device", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            GgufHunterFilter.entries.forEach { chip ->
                val selected = filter == chip
                Text(
                    text = when (chip) {
                        GgufHunterFilter.ALL -> "All"
                        GgufHunterFilter.BEST_FIT -> "Best Fit"
                        GgufHunterFilter.FAST -> "Fast"
                        GgufHunterFilter.UNCENSORED -> "Uncensored"
                    },
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else ext.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) MaterialTheme.colorScheme.surface else ext.surfaceElevated)
                        .border(1.dp, if (selected) ext.border else ext.surfaceElevated, RoundedCornerShape(10.dp))
                        .clickable { filter = chip }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        val ranked = if (hardware != null) GgufHunterCatalog.ranked(hardware, filter) else GgufHunterCatalog.models
        if (ranked.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = emptyFilterMessage(filter),
                    fontSize = 12.sp,
                    color = ext.textSecondary
                )
                if (filter != GgufHunterFilter.ALL) {
                    OutlinedButton(
                        onClick = { filter = GgufHunterFilter.ALL },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Show all models") }
                }
            }
        }
        ranked.forEach { model ->
            val rating = hardware?.let { GgufFitScorer.rate(model.sizeBytes, it) }
            HunterModelCard(
                title = model.title,
                subtitle = "${model.quant} · ${LocalGgufSettings.formatSize(model.sizeBytes)} · ${model.summary}",
                rating = rating,
                tags = buildList {
                    if (model.fast) add("Fast")
                    if (model.uncensored) add("Uncensored")
                },
                enabled = !busy && rating != GgufFitRating.TOO_LARGE,
                actionLabel = "Download",
                onAction = {
                    busy = true
                    val dl = GgufModelDownloader(ctx)
                    downloader = dl
                    scope.launch {
                        val result = runCatching {
                            dl.download(model.asHfFile()) { p ->
                                withContext(Dispatchers.Main.immediate) { progress = p }
                            }
                        }
                        progress = null
                        downloader = null
                        busy = false
                        result.onSuccess {
                            refreshDownloaded()
                            onStatus(true, "Downloaded ${model.fileName}")
                        }.onFailure { err ->
                            refreshDownloaded()
                            onStatus(false, err.message ?: "Download failed")
                        }
                    }
                }
            )
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search Hugging Face") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(
            onClick = {
                if (query.isBlank()) return@OutlinedButton
                busy = true
                scope.launch {
                    val result = runCatching { HuggingFaceGgufClient.search(query) }
                    busy = false
                    result.onSuccess {
                        searchResults = it
                        expandedRepo = null
                        repoFiles = emptyList()
                        onStatus(true, "Found ${it.size} GGUF repositories")
                    }.onFailure { err ->
                        onStatus(false, err.message ?: "Search failed")
                    }
                }
            },
            enabled = !busy && query.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Search Hugging Face") }

        searchResults.forEach { repo ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .clickable {
                        busy = true
                        scope.launch {
                            val result = runCatching { HuggingFaceGgufClient.listRepoFiles(repo.repoId) }
                            busy = false
                            result.onSuccess {
                                expandedRepo = repo.repoId
                                repoFiles = it
                            }.onFailure { err ->
                                onStatus(false, err.message ?: "Could not list GGUF files")
                            }
                        }
                    }
                    .padding(12.dp)
            ) {
                Text(repo.repoId, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("${repo.downloads} downloads", fontSize = 12.sp, color = ext.textSecondary)
            }
            if (expandedRepo == repo.repoId) {
                repoFiles.forEach { file ->
                    val rating = hardware?.let { GgufFitScorer.rate(file.sizeBytes, it) }
                    HunterModelCard(
                        title = file.fileName,
                        subtitle = LocalGgufSettings.formatSize(file.sizeBytes),
                        rating = rating,
                        enabled = !busy && rating != GgufFitRating.TOO_LARGE,
                        actionLabel = "Download",
                        onAction = {
                            busy = true
                            val dl = GgufModelDownloader(ctx)
                            downloader = dl
                            scope.launch {
                                val result = runCatching {
                                    dl.download(file) { p ->
                                        withContext(Dispatchers.Main.immediate) { progress = p }
                                    }
                                }
                                progress = null
                                downloader = null
                                busy = false
                                result.onSuccess {
                                    refreshDownloaded()
                                    onStatus(true, "Downloaded ${file.fileName}")
                                }.onFailure { err ->
                                    refreshDownloaded()
                                    onStatus(false, err.message ?: "Download failed")
                                }
                            }
                        }
                    )
                }
            }
        }

        progress?.let { p ->
            Text(
                "Downloading ${p.fileName}: ${LocalGgufSettings.formatSize(p.downloadedBytes)} / ${LocalGgufSettings.formatSize(p.totalBytes)} · ${p.percent}%",
                fontSize = 12.sp,
                color = ext.textSecondary
            )
            LinearProgressIndicator(
                progress = { if (p.totalBytes <= 0L) 0f else p.downloadedBytes.toFloat() / p.totalBytes.toFloat() },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = { downloader?.cancel() },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Cancel") }
        }

        if (downloaded.isNotEmpty()) {
            Text("Downloaded models", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            downloaded.forEach { item ->
                HunterModelCard(
                    title = item.fileName,
                    subtitle = LocalGgufSettings.formatSize(item.sizeBytes),
                    rating = hardware?.let { GgufFitScorer.rate(item.sizeBytes, it) },
                    enabled = !busy,
                    actionLabel = "Select & Load",
                    secondaryLabel = "Delete",
                    onAction = {
                        busy = true
                        scope.launch {
                            LocalGgufRuntime.unload("Model changed")
                            val hw = hardware ?: DeviceHardwareProfiler.profile(ctx)
                            store.update { cfg -> applyHunterSelection(cfg, item, hw) }
                            val (ok, msg) = LocalGgufRuntime.load(store.config.value)
                            busy = false
                            onStatus(ok, msg)
                        }
                    },
                    onSecondary = {
                        if (store.config.value.localGgufModelPath == item.path) {
                            LocalGgufRuntime.unload("Model deleted")
                            store.update {
                                it.copy(localGgufModelPath = "", localGgufFileName = "", localGgufSizeBytes = 0L, localGgufSourceUri = "")
                            }
                        }
                        LocalGgufModelStore.deleteDownloaded(ctx, item.path)
                        refreshDownloaded()
                        onStatus(true, "Deleted ${item.fileName}")
                    }
                )
            }
        }
    }
}

private fun emptyFilterMessage(filter: GgufHunterFilter): String {
    return when (filter) {
        GgufHunterFilter.BEST_FIT -> "No curated models are a Best Fit for this phone right now."
        GgufHunterFilter.FAST -> "No curated Fast models match this filter."
        GgufHunterFilter.UNCENSORED -> "No curated Uncensored models match this filter."
        GgufHunterFilter.ALL -> "No curated models are available."
    }
}

@Composable
private fun HunterModelCard(
    title: String,
    subtitle: String,
    rating: GgufFitRating?,
    enabled: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    tags: List<String> = emptyList()
) {
    val ext = LocalSkydiveColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ext.surfaceElevated)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
        Text(subtitle, fontSize = 12.sp, color = ext.textSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (rating != null) {
                Text(
                    rating.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = when (rating) {
                        GgufFitRating.BEST_FIT -> SkydiveColors.Emerald
                        GgufFitRating.FITS -> SkydiveColors.Sky
                        GgufFitRating.TIGHT -> SkydiveColors.Amber
                        GgufFitRating.TOO_LARGE -> SkydiveColors.Rose
                    }
                )
            }
            tags.forEach { tag ->
                Text(
                    tag,
                    fontSize = 12.sp,
                    color = if (tag == "Uncensored") SkydiveColors.Amber else SkydiveColors.Sky
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onAction,
                enabled = enabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            ) { Text(actionLabel) }
            if (secondaryLabel != null && onSecondary != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) { Text(secondaryLabel) }
            }
        }
    }
}

private fun applyHunterSelection(
    config: AgentConfig,
    item: ImportedGguf,
    hardware: DeviceHardwareSnapshot
): AgentConfig {
    val next = config.copy(
        localGgufModelPath = item.path,
        localGgufFileName = item.fileName,
        localGgufSizeBytes = item.sizeBytes,
        localGgufSourceUri = item.sourceUri
    )
    return if (config.localInferenceCustomized) {
        LocalGgufSettings.sanitize(next)
    } else {
        LocalGgufSettings.sanitize(
            next.copy(
                localThreads = hardware.recommendedThreads,
                localContextSize = hardware.recommendedContextSize
            )
        )
    }
}
