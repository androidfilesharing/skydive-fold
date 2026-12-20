package com.skydive.fold.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.llm.LocalGgufModelStore
import com.skydive.fold.core.llm.LocalGgufRuntime
import com.skydive.fold.core.llm.LocalGgufSettings
import com.skydive.fold.ui.components.SkydiveButtonLabel
import com.skydive.fold.ui.components.SkydiveEqualButtonRow
import com.skydive.fold.ui.components.SkydiveOutlinedButton
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsGgufSection() {
    val store = SkydiveApp.instance.configStore
    val config by store.config.collectAsState()
    val runtime by LocalGgufRuntime.status.collectAsState()
    val ext = LocalSkydiveColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var importMsg by remember { mutableStateOf<String?>(null) }
    var importOk by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(config.localGgufFileName, config.localGgufSizeBytes) {
        LocalGgufRuntime.syncSelection(config)
    }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        importMsg = "Importing GGUF model…"
        importOk = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { LocalGgufModelStore.importModel(ctx, uri) }
            }
            result.onSuccess { imported ->
                LocalGgufRuntime.unload("Model changed")
                store.update {
                    LocalGgufSettings.sanitize(
                        it.copy(
                            localGgufModelPath = imported.path,
                            localGgufFileName = imported.fileName,
                            localGgufSizeBytes = imported.sizeBytes,
                            localGgufSourceUri = imported.sourceUri
                        )
                    )
                }
                importOk = true
                importMsg = "Imported ${imported.fileName}"
            }.onFailure { err ->
                importOk = false
                importMsg = err.message ?: "Could not import the GGUF file."
            }
            busy = false
        }
    }

    val mmprojPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { LocalGgufModelStore.importMmproj(ctx, uri) }
            }
            result.onSuccess { imported ->
                store.update {
                    it.copy(
                        localMmprojPath = imported.path,
                        localMmprojFileName = imported.fileName
                    )
                }
                importOk = true
                importMsg = "Imported projector ${imported.fileName}. UI-tree mode does not require it."
            }.onFailure { err ->
                importOk = false
                importMsg = err.message ?: "Could not import the projector file."
            }
            busy = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Runs a local .gguf model with llama.cpp. After a model is on the device, typed commands work with no API key and no internet. Typed commands use the UI tree.",
            fontSize = 12.sp,
            color = ext.textSecondary
        )

        SettingsGgufHunterSection(
            onStatus = { ok, msg ->
                importOk = ok
                importMsg = msg
            }
        )

        SkydiveOutlinedButton(
            label = if (config.localGgufFileName.isBlank()) "Import local .gguf" else "Replace local .gguf",
            onClick = { modelPicker.launch(arrayOf("*/*")) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = if (config.localGgufFileName.isBlank()) {
                "No model selected"
            } else {
                "${config.localGgufFileName} · ${LocalGgufSettings.formatSize(config.localGgufSizeBytes)}"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Status: ${runtime.state.name.lowercase().replaceFirstChar { it.titlecase() }}" +
                if (runtime.message.isNotBlank()) " · ${runtime.message}" else "",
            fontSize = 12.sp,
            color = if (runtime.isLoaded) SkydiveColors.Emerald else ext.textSecondary
        )

        SkydiveEqualButtonRow {
            SkydiveOutlinedButton(
                onClick = {
                    busy = true
                    scope.launch {
                        val (ok, msg) = LocalGgufRuntime.load(store.config.value)
                        importOk = ok
                        importMsg = msg
                        busy = false
                    }
                },
                enabled = !busy && config.localGgufModelPath.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) { SkydiveButtonLabel("Load") }
            SkydiveOutlinedButton(
                onClick = {
                    LocalGgufRuntime.unload("Unloaded")
                    importOk = true
                    importMsg = "Model unloaded"
                },
                enabled = !busy,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) { SkydiveButtonLabel("Unload") }
        }

        SkydiveOutlinedButton(
            label = if (config.localMmprojFileName.isBlank()) "Optional mmproj file"
            else "Projector: ${config.localMmprojFileName}",
            onClick = { mmprojPicker.launch(arrayOf("*/*")) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = "Vision projectors are optional. This provider works from the UI tree without a screenshot.",
            fontSize = 12.sp,
            color = ext.textSecondary
        )

        NumberSettingField(
            label = "Context size",
            value = config.localContextSize.toString(),
            onCommit = { raw ->
                raw.toIntOrNull()?.let { v ->
                    store.update { LocalGgufSettings.sanitize(it.copy(localContextSize = v, localInferenceCustomized = true)) }
                }
            }
        )
        NumberSettingField(
            label = "CPU threads",
            value = config.localThreads.toString(),
            onCommit = { raw ->
                raw.toIntOrNull()?.let { v ->
                    store.update { LocalGgufSettings.sanitize(it.copy(localThreads = v, localInferenceCustomized = true)) }
                }
            }
        )
        NumberSettingField(
            label = "Max tokens",
            value = config.localMaxTokens.toString(),
            onCommit = { raw ->
                raw.toIntOrNull()?.let { v ->
                    store.update { LocalGgufSettings.sanitize(it.copy(localMaxTokens = v, localInferenceCustomized = true)) }
                }
            }
        )
        NumberSettingField(
            label = "Temperature",
            value = config.localTemperature.toString(),
            keyboardType = KeyboardType.Decimal,
            onCommit = { raw ->
                raw.toFloatOrNull()?.let { v ->
                    store.update { LocalGgufSettings.sanitize(it.copy(localTemperature = v, localInferenceCustomized = true)) }
                }
            }
        )
        NumberSettingField(
            label = "GPU offload layers (0 = CPU)",
            value = config.localGpuLayers.toString(),
            onCommit = { raw ->
                raw.toIntOrNull()?.let { v ->
                    store.update { LocalGgufSettings.sanitize(it.copy(localGpuLayers = v, localInferenceCustomized = true)) }
                }
            }
        )
        Text(
            text = "Defaults are tuned for flagship Snapdragon phones. If GPU offload is unavailable, inference falls back to CPU.",
            fontSize = 12.sp,
            color = ext.textSecondary
        )

        importMsg?.let { msg ->
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = msg,
                fontSize = 12.sp,
                color = when (importOk) {
                    true -> SkydiveColors.Emerald
                    false -> SkydiveColors.Rose
                    null -> ext.textSecondary
                }
            )
        }
    }
}

@Composable
private fun NumberSettingField(
    label: String,
    value: String,
    keyboardType: KeyboardType = KeyboardType.Number,
    onCommit: (String) -> Unit
) {
    var draft by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth()
    )
    LaunchedEffect(draft) {
        if (draft != value) {
            kotlinx.coroutines.delay(350L)
            onCommit(draft)
        }
    }
}
