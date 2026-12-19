package com.skydive.fold.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.MediaProjectionPermissionActivity
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.ThemePreference
import com.skydive.fold.core.llm.LlmClientFactory
import com.skydive.fold.core.llm.LlmProviderKind
import com.skydive.fold.core.shizuku.ShizukuStatus
import com.skydive.fold.service.SkydiveLiveForegroundService
import com.skydive.fold.service.WakeWordForegroundService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.components.SkydiveOutlinedButton
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(isExpandedScreen: Boolean) {
    val store = SkydiveApp.instance.configStore
    val config by store.config.collectAsState()
    val shizukuBridge = SkydiveApp.instance.shizukuBridge
    val shizukuStatus by shizukuBridge.status.collectAsState()
    val projectionEngine = SkydiveApp.instance.mediaProjectionEngine
    val projectionActive by projectionEngine.isActive.collectAsState()
    val ext = LocalSkydiveColors.current
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    var showKey by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isExpandedScreen) 28.dp else 18.dp, vertical = 16.dp)
    ) {
        Column {
            Text(
                text = "Skydive Settings",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Choose a provider. Cloud providers need an API key. On-device GGUF runs offline with a local model file.",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary
            )
        }

        SectionLabel("AI provider")
        MinimalCard {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                LlmProviderKind.entries.chunked(2).forEach { rowKinds ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                    ) {
                        rowKinds.forEach { kind ->
                            BoxChip(
                                label = kind.label,
                                selected = config.provider == kind,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                onClick = { store.update { it.copy(provider = kind) } }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            if (config.provider == LlmProviderKind.ON_DEVICE_GGUF) {
                SettingsGgufSection()
            } else {
            val currentKey = when (config.provider) {
                LlmProviderKind.GEMINI -> config.geminiApiKey
                LlmProviderKind.OPENAI_COMPATIBLE -> config.openaiApiKey
                LlmProviderKind.ANTHROPIC -> config.anthropicApiKey
                LlmProviderKind.ON_DEVICE_GGUF -> ""
            }
            var draftKey by remember(config.provider, currentKey) { mutableStateOf(currentKey) }
            LaunchedEffect(draftKey, config.provider) {
                if (draftKey == currentKey) return@LaunchedEffect
                delay(280L)
                store.update {
                    when (config.provider) {
                        LlmProviderKind.GEMINI -> it.copy(geminiApiKey = draftKey.trim())
                        LlmProviderKind.OPENAI_COMPATIBLE -> it.copy(openaiApiKey = draftKey.trim())
                        LlmProviderKind.ANTHROPIC -> it.copy(anthropicApiKey = draftKey.trim())
                        LlmProviderKind.ON_DEVICE_GGUF -> it
                    }
                }
            }

            OutlinedTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                label = { Text("${config.provider.label} API key") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) SkydiveIcons.VisibilityOff else SkydiveIcons.Visibility,
                            contentDescription = "Show API key"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (config.provider != LlmProviderKind.GEMINI) {
                Spacer(modifier = Modifier.height(10.dp))
                val currentBase = if (config.provider == LlmProviderKind.OPENAI_COMPATIBLE) config.openaiBaseUrl else config.anthropicBaseUrl
                var draftBase by remember(config.provider, currentBase) { mutableStateOf(currentBase) }
                LaunchedEffect(draftBase, config.provider) {
                    if (draftBase == currentBase) return@LaunchedEffect
                    delay(280L)
                    store.update {
                        if (config.provider == LlmProviderKind.OPENAI_COMPATIBLE) it.copy(openaiBaseUrl = draftBase.trim())
                        else it.copy(anthropicBaseUrl = draftBase.trim())
                    }
                }
                OutlinedTextField(
                    value = draftBase,
                    onValueChange = { draftBase = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            val currentModel = when (config.provider) {
                LlmProviderKind.GEMINI -> config.customGeminiModel
                LlmProviderKind.OPENAI_COMPATIBLE -> config.openaiModel
                LlmProviderKind.ANTHROPIC -> config.anthropicModel
                LlmProviderKind.ON_DEVICE_GGUF -> config.localGgufFileName
            }
            var draftModel by remember(config.provider, currentModel) { mutableStateOf(currentModel) }
            LaunchedEffect(draftModel, config.provider) {
                if (draftModel == currentModel) return@LaunchedEffect
                delay(280L)
                store.update {
                    when (config.provider) {
                        LlmProviderKind.GEMINI -> it.copy(customGeminiModel = draftModel.trim())
                        LlmProviderKind.OPENAI_COMPATIBLE -> it.copy(openaiModel = draftModel.trim())
                        LlmProviderKind.ANTHROPIC -> it.copy(anthropicModel = draftModel.trim())
                        LlmProviderKind.ON_DEVICE_GGUF -> it
                    }
                }
            }
            OutlinedTextField(
                value = draftModel,
                onValueChange = { draftModel = it },
                label = { Text("Model ID") },
                placeholder = { Text(config.provider.defaultModel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(10.dp))
            SkydiveOutlinedButton(
                onClick = {
                    val key = draftKey.trim().ifBlank { config.activeApiKey }
                    if (key.isBlank()) {
                        testOk = false
                        testMsg = "API key is empty."
                        return@SkydiveOutlinedButton
                    }
                    testOk = null
                    testMsg = "Testing ${config.provider.label}..."
                    scope.launch {
                        val snapshot = store.config.value.copy(
                            geminiApiKey = if (config.provider == LlmProviderKind.GEMINI) key else store.config.value.geminiApiKey,
                            openaiApiKey = if (config.provider == LlmProviderKind.OPENAI_COMPATIBLE) key else store.config.value.openaiApiKey,
                            anthropicApiKey = if (config.provider == LlmProviderKind.ANTHROPIC) key else store.config.value.anthropicApiKey
                        )
                        val (ok, msg) = LlmClientFactory.testConnection(snapshot)
                        testOk = ok
                        testMsg = msg
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                com.skydive.fold.ui.components.SkydiveButtonLabel("Test connection")
            }

            testMsg?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    color = when (testOk) {
                        true -> SkydiveColors.Emerald
                        false -> SkydiveColors.Rose
                        null -> ext.textSecondary
                    }
                )
            }

            if (config.provider == LlmProviderKind.GEMINI) {
                Spacer(modifier = Modifier.height(14.dp))
                SettingToggleRow(
                    title = "Native WebRTC Live mode",
                    subtitle = "Streams Opus audio with echo cancellation and live screen video. Falls back to WebSocket if the key cannot use WebRTC.",
                    checked = config.enableLiveWebRtc,
                    onCheckedChange = { v -> store.update { it.copy(enableLiveWebRtc = v) } }
                )

                Spacer(modifier = Modifier.height(12.dp))
                Text("Sky voice", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf("Aoede", "Puck", "Kore", "Fenrir").forEach { voice ->
                        BoxChip(
                            label = voice,
                            selected = config.geminiLiveVoice == voice,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(geminiLiveVoice = voice) } }
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Typed commands use this provider. Real-time Live voice currently requires Gemini.",
                    fontSize = 12.sp,
                    color = ext.textSecondary
                )
            }
            }
        }

        SectionLabel("Vision, cursor, and privacy")
        MinimalCard {
            SettingToggleRow(
                title = "Real-time screen vision (MediaProjection)",
                subtitle = if (projectionActive) "On · Live visual stream is active"
                else "Ask once during Live so Sky can see the screen and games in real time",
                checked = config.enableMediaProjectionVision,
                onCheckedChange = { v ->
                    store.update { it.copy(enableMediaProjectionVision = v) }
                    if (!v && projectionActive) {
                        SkydiveLiveForegroundService.stopProjectionOnly(ctx)
                    } else if (v) {
                        projectionEngine.sessionDeclinedByUser = false
                    }
                }
            )
            if (config.enableMediaProjectionVision) {
                Spacer(modifier = Modifier.height(8.dp))
                SkydiveOutlinedButton(
                    label = if (projectionActive) "Stop real-time vision" else "Start real-time vision now",
                    onClick = {
                        if (projectionActive) {
                            SkydiveLiveForegroundService.stopProjectionOnly(ctx)
                        } else {
                            projectionEngine.sessionDeclinedByUser = false
                            ctx.startActivity(
                                MediaProjectionPermissionActivity.createIntent(
                                    context = ctx,
                                    startLiveAfter = false
                                )
                            )
                        }
                    },
                    fontSize = 12.5.sp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Window-only screenshots on Android 14+",
                subtitle = "Use takeScreenshotOfWindow so the Orb is not captured when MediaProjection is off",
                checked = config.enableWindowOnlyScreenshot,
                onCheckedChange = { v -> store.update { it.copy(enableWindowOnlyScreenshot = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Smooth 3D cursor and 2-finger multi-touch",
                subtitle = "Animated gliding cursor for one-finger and simultaneous two-finger gestures",
                checked = config.enableGlidingCursor,
                onCheckedChange = { v -> store.update { it.copy(enableGlidingCursor = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Duck media volume during Live",
                subtitle = "Temporarily lower media volume without pausing playback so the mic stays clear",
                checked = config.autoDuckMediaDuringLive,
                onCheckedChange = { v -> store.update { it.copy(autoDuckMediaDuringLive = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Confirm sensitive actions",
                subtitle = "Require an explicit tap before send, post, pay, transfer, buy, or delete",
                checked = config.confirmSensitiveActions,
                onCheckedChange = { v -> store.update { it.copy(confirmSensitiveActions = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Privacy Shield redaction",
                subtitle = "Mask passwords, OTP/2FA codes, CVV/card numbers, and API keys on every outbound frame",
                checked = config.enablePrivacyRedaction,
                onCheckedChange = { v -> store.update { it.copy(enablePrivacyRedaction = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            var draftSensitive by remember(config.extraSensitivePackages) { mutableStateOf(config.extraSensitivePackages) }
            LaunchedEffect(draftSensitive) {
                if (draftSensitive == config.extraSensitivePackages) return@LaunchedEffect
                delay(280L)
                store.update { it.copy(extraSensitivePackages = draftSensitive) }
            }
            OutlinedTextField(
                value = draftSensitive,
                onValueChange = { draftSensitive = it },
                label = { Text("Extra sensitive app packages") },
                placeholder = { Text("com.example.bank, com.example.wallet") },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Built-in coverage includes major US banks, brokerages, payment apps, and password managers. Add more package names here.",
                fontSize = 12.sp,
                color = ext.textSecondary
            )
        }

        SectionLabel("Local utilities and optional accelerator")
        MinimalCard {
            SettingToggleRow(
                title = "Layer 0 local fast path",
                subtitle = "Instant volume, flashlight, alarm, timer, calculator, and app launch",
                checked = config.enableFastPath,
                onCheckedChange = { v -> store.update { it.copy(enableFastPath = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Optional Shizuku turbo (${shizukuStatus.label})",
                subtitle = "Off by default. Falls back to Accessibility when Shizuku is missing or stopped.",
                checked = config.enableShizukuBackend,
                onCheckedChange = { v ->
                    store.update { it.copy(enableShizukuBackend = v) }
                    if (v) shizukuBridge.refreshAndAutoBind() else shizukuBridge.unbindQuietly()
                }
            )
            if (config.enableShizukuBackend) {
                Spacer(modifier = Modifier.height(8.dp))
                SkydiveOutlinedButton(
                    label = "Check / connect Shizuku",
                    onClick = {
                        when (shizukuBridge.refreshStatus()) {
                            ShizukuStatus.PERMISSION_REQUIRED -> shizukuBridge.requestPermission()
                            ShizukuStatus.STOPPED -> shizukuBridge.openShizukuApp(ctx)
                            else -> shizukuBridge.refreshAndAutoBind()
                        }
                    },
                    fontSize = 12.5.sp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Offline wake word \"Hey Sky\"",
                subtitle = "Say \"Hey Sky\" at any time without interrupting video playback",
                checked = config.enableWakeWord,
                onCheckedChange = { enabled ->
                    store.update { it.copy(enableWakeWord = enabled) }
                    if (enabled) WakeWordForegroundService.start(ctx) else WakeWordForegroundService.stop(ctx)
                }
            )

            if (config.enableWakeWord) {
                Spacer(modifier = Modifier.height(12.dp))
                SettingToggleRow(
                    title = "Request screen capture on wake word",
                    subtitle = "Uses MediaProjection for faster vision. Turn off for a fully hands-free start.",
                    checked = config.requireProjectionOnWakeWord,
                    onCheckedChange = { enabled ->
                        store.update { it.copy(requireProjectionOnWakeWord = enabled) }
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            SkydiveOutlinedButton(
                label = "Set as default digital assistant",
                onClick = {
                    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(intent) }.onFailure {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                fontSize = 12.5.sp,
                modifier = Modifier.fillMaxWidth()
            )
        }

        SectionLabel("Appearance")
        MinimalCard {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                ThemePreference.entries.forEach { t ->
                    BoxChip(
                        label = t.label,
                        selected = config.themePreference == t,
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(themePreference = t) } }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val ext = LocalSkydiveColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = ext.textSecondary
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun BoxChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ext = LocalSkydiveColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(if (selected) 1.dp else 0.dp, if (selected) ext.border else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(vertical = 10.dp, horizontal = 12.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else ext.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
