package com.skydive.fold.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.skydive.fold.ui.theme.SkydiveIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.CloudProvider
import com.skydive.fold.core.config.GlmEndpointMode
import com.skydive.fold.core.config.ThemePreference
import com.skydive.fold.core.config.VisionAttachMode
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import com.skydive.fold.core.llm.ChatGptResponsesClient
import com.skydive.fold.core.llm.GeminiClient
import com.skydive.fold.core.llm.OpenAiCompatibleClient
import com.skydive.fold.core.memory.ExecutionTier
import com.skydive.fold.core.shizuku.ShizukuStatus
import com.skydive.fold.service.WakeWordForegroundService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(isExpandedScreen: Boolean) {
    val store = SkydiveApp.instance.configStore
    val config by store.config.collectAsState()
    val oauthManager = SkydiveApp.instance.chatGptOAuthManager
    val oauthState by oauthManager.state.collectAsState()
    val ext = LocalSkydiveColors.current
    val scope = rememberCoroutineScope()
    val localCtx = LocalContext.current

    var showKey by remember { mutableStateOf(false) }
    var npuStatusMsg by remember { mutableStateOf<String?>(null) }
    var cloudTestMsg by remember { mutableStateOf<String?>(null) }
    var cloudTestOk by remember { mutableStateOf<Boolean?>(null) }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isExpandedScreen) 28.dp else 18.dp, vertical = 16.dp)
    ) {
        Column {
            Text(
                text = "Setelan Mesin 3-Tier",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Atur jalur lokal gratis, server NPU, dan otak Cloud Frontier",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary
            )
        }

        // DIRECT CHATGPT ACCOUNT OAUTH LOGIN CARD (Freedive / Pip `chatgpt.tokens.use.direct`)
        SectionLabel("Otak Akun ChatGPT (Login OAuth · Tanpa Biaya API)")
        ChatGptOAuthLoginCard(
            oauthState = oauthState,
            preferChatGptSplitBrain = config.preferChatGptForAutonomousBrain,
            onSignInClick = {
                oauthManager.startBrowserSignIn(localCtx) { bestModel ->
                    store.update { cur ->
                        cur.copy(
                            chatGptOAuthSignedIn = true,
                            chatGptOAuthModel = bestModel,
                            preferChatGptForAutonomousBrain = true
                        )
                    }
                }
            },
            onCancelSignIn = { oauthManager.cancelPendingSignIn() },
            onRefreshCatalog = {
                scope.launch {
                    runCatching { oauthManager.fetchAvailableModels() }
                }
            },
            onSelectCatalogModel = { slug ->
                oauthManager.setSelectedModel(slug)
                store.update { it.copy(chatGptOAuthModel = slug) }
            },
            onTogglePreferSplitBrain = { pref ->
                store.update { it.copy(preferChatGptForAutonomousBrain = pref) }
            },
            onSignOut = {
                oauthManager.signOut()
                store.update { cur ->
                    cur.copy(
                        chatGptOAuthSignedIn = false,
                        cloudProvider = if (cur.cloudProvider == CloudProvider.CHATGPT_OAUTH) CloudProvider.GEMINI else cur.cloudProvider
                    )
                }
            }
        )

        // LAYER 0 & LAYER 1: Local Routing
        SectionLabel("Layer 0 & Layer 1 · Lokal (Rp 0)")
        MinimalCard {
            SettingToggleRow(
                title = "Layer 0: Instant Local Fast-Path",
                subtitle = "Buka app, intent, dan ketuk UI langsung (<0,3 dtk, Rp 0)",
                checked = config.enableFastPath,
                onCheckedChange = { v -> store.update { it.copy(enableFastPath = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Layer 1: Local NPU (llama.cpp / Sico-GUI-4B)",
                subtitle = "Sambungkan ke server llama.cpp Hexagon NPU lokal di HP",
                checked = config.enableLocalNpu,
                onCheckedChange = { v -> store.update { it.copy(enableLocalNpu = v) } }
            )
            if (config.enableLocalNpu) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = config.localNpuBaseUrl,
                    onValueChange = { v -> store.update { it.copy(localNpuBaseUrl = v) } },
                    label = { Text("Endpoint Lokal (mis. http://127.0.0.1:8080/v1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.localNpuModel,
                    onValueChange = { v -> store.update { it.copy(localNpuModel = v) } },
                    label = { Text("Nama Model NPU") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        npuStatusMsg = "Menguji koneksi lokal..."
                        scope.launch {
                            val ok = OpenAiCompatibleClient(
                                baseUrl = config.localNpuBaseUrl,
                                apiKey = "",
                                modelId = config.localNpuModel,
                                tier = ExecutionTier.LOCAL_NPU,
                                isLocal = true
                            ).pingHealth()
                            npuStatusMsg = if (ok) "Server NPU lokal aktif & siap!" else "Server NPU tidak merespons di alamat tersebut."
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Tes Koneksi Server NPU Lokal")
                }
                npuStatusMsg?.let { msg ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (msg.contains("aktif")) SkydiveColors.Emerald else SkydiveColors.Amber
                    )
                }
            }
        }

        // LAYER 2: Cloud Frontier Brain
        SectionLabel("Layer 2 · Cloud Frontier Brain")
        MinimalCard {
            SettingToggleRow(
                title = "Aktifkan Otak Cloud Frontier",
                subtitle = "Dipakai untuk tugas rumit, lintas-app, dan konteks panjang",
                checked = config.enableCloudBrain,
                onCheckedChange = { v -> store.update { it.copy(enableCloudBrain = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))

            // Provider Selector Pills (Clean 2x2 Grid so labels never clip on Cover 6.5")
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                CloudProvider.entries.chunked(2).forEach { pair ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        pair.forEach { p ->
                            BoxChip(
                                label = p.displayName,
                                selected = config.cloudProvider == p,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    store.update { cur ->
                                        val savedMap = cur.customModelsByProvider + (cur.cloudProvider to cur.customModelId)
                                        cur.copy(
                                            cloudProvider = p,
                                            customModelId = savedMap[p].orEmpty(),
                                            customModelsByProvider = savedMap
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (config.cloudProvider == CloudProvider.CHATGPT_OAUTH) {
                Text(
                    text = if (oauthState.isSignedIn) {
                        "Akun ChatGPT aktif (${oauthState.selectedModel}) · Tidak perlu API Key!"
                    } else {
                        "Ketuk tombol 'Login dengan Akun ChatGPT' pada kartu di paling atas halaman ini."
                    },
                    fontSize = 12.5.sp,
                    color = if (oauthState.isSignedIn) SkydiveColors.Emerald else SkydiveColors.Amber
                )
            } else {
                val keyLabel = "${config.cloudProvider.displayName} API Key"
                val persistedKey = when (config.cloudProvider) {
                    CloudProvider.CHATGPT_OAUTH -> ""
                    CloudProvider.GEMINI -> config.geminiApiKey
                    CloudProvider.ZAI_GLM -> config.glmApiKey
                    CloudProvider.OPENAI -> config.openAiApiKey
                    CloudProvider.OPENROUTER -> config.openRouterApiKey
                }
                var draftKey by remember(config.cloudProvider, persistedKey) { mutableStateOf(persistedKey) }
                LaunchedEffect(draftKey, config.cloudProvider) {
                    if (draftKey == persistedKey) return@LaunchedEffect
                    delay(280L)
                    val targetProvider = config.cloudProvider
                    val toSave = draftKey
                    store.update { cur ->
                        when (targetProvider) {
                            CloudProvider.CHATGPT_OAUTH -> cur
                            CloudProvider.GEMINI -> cur.copy(geminiApiKey = toSave)
                            CloudProvider.ZAI_GLM -> cur.copy(glmApiKey = toSave)
                            CloudProvider.OPENAI -> cur.copy(openAiApiKey = toSave)
                            CloudProvider.OPENROUTER -> cur.copy(openRouterApiKey = toSave)
                        }
                    }
                }

                OutlinedTextField(
                    value = draftKey,
                    onValueChange = { draftKey = it },
                    label = { Text(keyLabel) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) SkydiveIcons.VisibilityOff else SkydiveIcons.Visibility,
                                contentDescription = "Tampilkan API Key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                var draftModel by remember(config.cloudProvider, config.customModelId) { mutableStateOf(config.customModelId) }
                LaunchedEffect(draftModel, config.cloudProvider) {
                    if (draftModel == config.customModelId) return@LaunchedEffect
                    delay(280L)
                    val targetProvider = config.cloudProvider
                    val toSave = draftModel
                    store.update { cur ->
                        cur.copy(
                            customModelId = toSave,
                            customModelsByProvider = cur.customModelsByProvider + (targetProvider to toSave)
                        )
                    }
                }

                OutlinedTextField(
                    value = draftModel,
                    onValueChange = { draftModel = it },
                    label = { Text("Model ID Opsional (kosongkan = ${config.cloudProvider.defaultModel})") },
                    singleLine = true,
                    isError = config.customModelLooksLikeKey,
                    modifier = Modifier.fillMaxWidth()
                )

                // Guard against accidental API key paste in Model ID field!
                if (config.customModelLooksLikeKey) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SkydiveColors.Amber.copy(alpha = 0.14f))
                            .border(1.dp, SkydiveColors.Amber.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = "Teks di kolom Model ID terlihat seperti API Key! Sistem otomatis mengabaikannya agar tidak error.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        OutlinedButton(
                            onClick = {
                                val misplaced = draftModel.trim().ifEmpty { config.customModelId.trim() }
                                draftKey = misplaced
                                draftModel = ""
                                store.update { cur ->
                                    val moved = when (cur.cloudProvider) {
                                        CloudProvider.CHATGPT_OAUTH -> cur
                                        CloudProvider.GEMINI -> cur.copy(geminiApiKey = misplaced)
                                        CloudProvider.ZAI_GLM -> cur.copy(glmApiKey = misplaced)
                                        CloudProvider.OPENAI -> cur.copy(openAiApiKey = misplaced)
                                        CloudProvider.OPENROUTER -> cur.copy(openRouterApiKey = misplaced)
                                    }
                                    moved.copy(
                                        customModelId = "",
                                        customModelsByProvider = cur.customModelsByProvider + (cur.cloudProvider to "")
                                    )
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Pindahkan ke kolom ${config.cloudProvider.displayName} API Key")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    val modelToTest = config.activeModelId
                    cloudTestMsg = "Menguji koneksi ${config.cloudProvider.displayName} ($modelToTest)..."
                    cloudTestOk = null
                    scope.launch {
                        if (config.cloudProvider == CloudProvider.CHATGPT_OAUTH) {
                            if (!oauthState.isSignedIn) {
                                cloudTestOk = false
                                cloudTestMsg = "Belum login ke Akun ChatGPT."
                                return@launch
                            }
                            val res = runCatching {
                                val r = ChatGptResponsesClient(
                                    oauthManager = oauthManager,
                                    modelId = oauthState.selectedModel,
                                    tier = ExecutionTier.CLOUD_FRONTIER
                                ).decideNextAction(
                                    systemPrompt = "Output JSON only: {\"action\":\"done\",\"answer\":\"OK\"}",
                                    userPrompt = "Ping"
                                )
                                true to "ChatGPT OAuth (${oauthState.selectedModel}) aktif & merespons dalam ${r.latencyMs} ms!"
                            }.getOrElse { e ->
                                false to "Gagal tes ChatGPT OAuth: ${e.message?.take(120)}"
                            }
                            cloudTestOk = res.first
                            cloudTestMsg = res.second
                            return@launch
                        }

                        val keyToTest = config.activeApiKey
                        if (keyToTest.isBlank()) {
                            cloudTestOk = false
                            cloudTestMsg = "API Key ${config.cloudProvider.displayName} masih kosong."
                            return@launch
                        }
                        val (ok, msg) = when (config.cloudProvider) {
                            CloudProvider.GEMINI -> GeminiClient(
                                baseUrl = config.activeBaseUrl,
                                apiKey = keyToTest,
                                modelId = modelToTest
                            ).testConnection()
                            else -> OpenAiCompatibleClient(
                                baseUrl = config.activeBaseUrl,
                                apiKey = keyToTest,
                                modelId = modelToTest,
                                tier = ExecutionTier.CLOUD_FRONTIER,
                                reasoningEffort = if (config.cloudProvider == CloudProvider.ZAI_GLM) {
                                    if (config.glmReasoningEffort == "auto") "low" else config.glmReasoningEffort
                                } else null
                            ).testConnection()
                        }
                        cloudTestOk = ok
                        cloudTestMsg = msg
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tes Koneksi ${config.cloudProvider.displayName} Sekarang")
            }
            cloudTestMsg?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    color = when (cloudTestOk) {
                        true -> SkydiveColors.Emerald
                        false -> SkydiveColors.Rose
                        null -> ext.textSecondary
                    }
                )
            }

            // Z.ai / BigModel GLM-5.4 Specific Controls (shown when GLM is primary OR configured as fallback)
            if (config.cloudProvider == CloudProvider.ZAI_GLM ||
                (config.enableAutoFallback && config.glmApiKey.isNotBlank())
            ) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Server & Reasoning GLM-5.4",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    GlmEndpointMode.entries.forEach { ep ->
                        BoxChip(
                            label = ep.label,
                            selected = config.glmEndpointMode == ep,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(glmEndpointMode = ep) } }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf("auto" to "Auto", "low" to "Cepat", "high" to "Seimbang", "max" to "Max").forEach { (eff, lbl) ->
                        BoxChip(
                            label = lbl,
                            selected = config.glmReasoningEffort == eff,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(glmReasoningEffort = eff) } }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            SettingToggleRow(
                title = "Auto-Fallback Cloud Cadangan",
                subtitle = config.secondaryFallbackProvider?.let { fb ->
                    "Aktif: otomatis pindah ke ${fb.displayName} jika provider utama limit/error"
                } ?: "Isi API Key cadangan di bawah (mis. Z.ai GLM-5.4) agar tidak pernah mandek",
                checked = config.enableAutoFallback,
                onCheckedChange = { v -> store.update { it.copy(enableAutoFallback = v) } }
            )
            if (config.enableAutoFallback) {
                Spacer(modifier = Modifier.height(8.dp))
                if (config.cloudProvider != CloudProvider.ZAI_GLM) {
                    OutlinedTextField(
                        value = config.glmApiKey,
                        onValueChange = { v -> store.update { it.copy(glmApiKey = v) } },
                        label = { Text("API Key Cadangan: Z.ai / BigModel GLM-5.4") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    OutlinedTextField(
                        value = config.geminiApiKey,
                        onValueChange = { v -> store.update { it.copy(geminiApiKey = v) } },
                        label = { Text("API Key Cadangan: Google Gemini") },
                        singleLine = true,
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Strategi Lampiran Visual (Mode Classic)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                VisionAttachMode.entries.forEach { vm ->
                    BoxChip(
                        label = vm.label,
                        selected = config.visionAttachMode == vm,
                        modifier = Modifier.weight(1f),
                        onClick = { store.update { it.copy(visionAttachMode = vm) } }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Fallback Visual UI-TARS 1.5 (OpenRouter)",
                subtitle = "Otomatis tebak koordinat piksel pada Canvas/Game (~\$0.10/1M)",
                checked = config.enableUiTarsFallback,
                onCheckedChange = { v -> store.update { it.copy(enableUiTarsFallback = v) } }
            )
            if (config.enableUiTarsFallback && config.cloudProvider != CloudProvider.OPENROUTER) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = config.openRouterApiKey,
                    onValueChange = { v -> store.update { it.copy(openRouterApiKey = v) } },
                    label = { Text("OpenRouter API Key (khusus UI-TARS)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // SKYDIVE 3.0 DUAL-ENGINE ALIVE EDITION
        SectionLabel("Skydive 3.0 — Voice Shell + Agen Otonom Frontier")
        val shizukuBridge = SkydiveApp.instance.shizukuBridge
        val shizukuStatus by shizukuBridge.status.collectAsState()
        val projectionEngine = SkydiveApp.instance.mediaProjectionEngine
        val projectionActive by projectionEngine.isActive.collectAsState()
        val ctx = LocalContext.current
        MinimalCard {
            SettingToggleRow(
                title = "Mode Skydive Live (Suara 2-Arah + Layar Real-Time)",
                subtitle = if (config.geminiApiKey.isNotBlank()) {
                    "Aktif via Gemini Live WebSocket (bisa ngobrol & sela kapan saja)"
                } else {
                    "Isi Gemini API Key di atas untuk membuka mode ngobrol 2-arah"
                },
                checked = config.enableGeminiLive,
                onCheckedChange = { v -> store.update { it.copy(enableGeminiLive = v) } }
            )
            if (config.enableGeminiLive) {
                Spacer(modifier = Modifier.height(12.dp))
                SettingToggleRow(
                    title = "Delegasi Agen Otonom Frontier (3.0)",
                    subtitle = "Serahkan otomatis tugas rumit multi-langkah ke Agen 1080px (${config.effectiveAutonomousProvider.displayName}) sambil suara Live tetap aktif untuk sela & arahkan",
                    checked = config.enableLiveAutonomousDelegation,
                    onCheckedChange = { v -> store.update { it.copy(enableLiveAutonomousDelegation = v) } }
                )
                if (config.glmApiKey.isNotBlank() && config.cloudProvider == CloudProvider.GEMINI) {
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingToggleRow(
                        title = "Split-Brain: Z.ai GLM-5.4 untuk Agen Otonom",
                        subtitle = "Gemini Live fokus suara super cepat (<0,4 dtk), Z.ai GLM-5.4 jalankan eksekusi multi-langkah & Otak Pemikir Dalam",
                        checked = config.preferGlmForAutonomousBrain,
                        onCheckedChange = { v -> store.update { it.copy(preferGlmForAutonomousBrain = v) } }
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Suara Asisten Sky (Gemini Live)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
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
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Maskot Kursor Hidup (Gliding Sky Cursor)",
                subtitle = "Maskot bermata meluncur ke tombol saat mengetuk & menggeser layar",
                checked = config.enableGlidingCursor,
                onCheckedChange = { v -> store.update { it.copy(enableGlidingCursor = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Auto-Kecilkan Volume Video Saat Live",
                subtitle = "Turunkan volume video sementara ke ~22% tanpa mem-pause agar mic jelas, lalu otomatis kembali saat Live selesai",
                checked = config.autoDuckMediaDuringLive,
                onCheckedChange = { v -> store.update { it.copy(autoDuckMediaDuringLive = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Mata Real-Time 30 FPS (MediaProjection GPU)",
                subtitle = if (projectionActive) {
                    "AKTIF (30 FPS 0-Jeda) · Sky melihat setiap gerakan layar & animasi cepat secara live"
                } else {
                    "Rekomendasi utama untuk aplikasi visual cepat, kanvas interaktif & game (otomatis minta izin 1x saat Live)"
                },
                checked = config.enableMediaProjectionVision,
                onCheckedChange = { v ->
                    store.update { it.copy(enableMediaProjectionVision = v) }
                    if (!v && projectionActive) {
                        com.skydive.fold.service.MediaProjectionVisionService.stop(ctx)
                    } else if (v) {
                        projectionEngine.sessionDeclinedByUser = false
                    }
                }
            )
            if (config.enableMediaProjectionVision) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        if (projectionActive) {
                            com.skydive.fold.service.MediaProjectionVisionService.stop(ctx)
                        } else {
                            projectionEngine.sessionDeclinedByUser = false
                            ctx.startActivity(
                                com.skydive.fold.MediaProjectionPermissionActivity.createIntent(
                                    context = ctx,
                                    startLiveAfter = false
                                )
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (projectionActive) "Matikan Mata 30 FPS" else "Aktifkan Mata Real-Time 30 FPS Sekarang",
                        fontSize = 12.5.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Foto Jendela Murni Android 14+ (Bebas Bayangan Orb)",
                subtitle = "Memotret permukaan aplikasi target saja (takeScreenshotOfWindow) sehingga Orb Sky, keyboard & notifikasi otomatis tidak ikut terfoto",
                checked = config.enableWindowOnlyScreenshot,
                onCheckedChange = { v -> store.update { it.copy(enableWindowOnlyScreenshot = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Pre-Upload Layar Saat Bicara (Speculative Pre-Warm)",
                subtitle = "Siapkan gambar layar selagi kamu berbicara agar langkah pertama langsung jalan (~0 ms tunggu foto)",
                checked = config.enableSpeculativePrewarm,
                onCheckedChange = { v -> store.update { it.copy(enableSpeculativePrewarm = v) } }
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Privacy Shield (Auto-Sensor Rahasia)",
                subtitle = "Tutup otomatis password, OTP, nomor kartu & API key sebelum dikirim ke Cloud",
                checked = config.enablePrivacyRedaction,
                onCheckedChange = { v -> store.update { it.copy(enablePrivacyRedaction = v) } }
            )
        }

        // SHIZUKU ZERO-ROOT PRIVILEGED ACCELERATOR (OPTIONAL)
        SectionLabel("Akselerator Sistem Shizuku (Opsional · Tanpa Root)")
        MinimalCard {
            SettingToggleRow(
                title = "Aktifkan Mode Turbo Shizuku",
                subtitle = "Status: ${shizukuStatus.label} · Tangkapan layar 0-jeda (3× lebih cepat), input tembus WebView/Game, dan kontrol langsung Wi-Fi/Bluetooth/Kecerahan/DND. Otomatis fallback ke Aksesibilitas jika mati.",
                checked = config.enableShizukuBackend,
                onCheckedChange = { v ->
                    store.update { it.copy(enableShizukuBackend = v) }
                    if (v) shizukuBridge.refreshAndAutoBind() else shizukuBridge.unbindQuietly()
                }
            )
            if (config.enableShizukuBackend) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            when (shizukuBridge.refreshStatus()) {
                                ShizukuStatus.PERMISSION_REQUIRED -> shizukuBridge.requestPermission()
                                ShizukuStatus.STOPPED -> shizukuBridge.openShizukuApp(ctx)
                                else -> shizukuBridge.refreshAndAutoBind()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = when (shizukuStatus) {
                                ShizukuStatus.READY -> "Shizuku Siap (Refresh)"
                                ShizukuStatus.PERMISSION_REQUIRED -> "Izinkan Shizuku"
                                ShizukuStatus.STOPPED -> "Buka Shizuku"
                                ShizukuStatus.NOT_INSTALLED -> "Shizuku Belum Ada"
                                else -> "Hubungkan Shizuku"
                            },
                            fontSize = 12.5.sp
                        )
                    }
                }
            }
        }

        // WAKE WORD & DEFAULT DIGITAL ASSISTANT ("HEY GOOGLE" STYLE SUMMON)
        SectionLabel("Panggil Seperti 'Hey Google'")
        MinimalCard {
            SettingToggleRow(
                title = "Wake Word Offline \"Sky\" / \"Halo Sky\"",
                subtitle = "Neural KWS offline Sherpa-ONNX (Rp 0, video/musik tetap jalan mulus tanpa ter-pause, jeda saat layar mati)",
                checked = config.enableWakeWord,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                            ctx,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        store.update { it.copy(enableWakeWord = enabled) }
                        if (micGranted) {
                            WakeWordForegroundService.start(ctx)
                        }
                    } else {
                        store.update { it.copy(enableWakeWord = false) }
                        WakeWordForegroundService.stop(ctx)
                    }
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(intent) }.onFailure {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Jadikan Skydive Asisten Digital Default (0% Baterai)")
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Tip Galaxy Z Fold 7: Buka Pengaturan → Fitur Lanjutan → Tombol Samping → Tekan 2× → Buka aplikasi → pilih \"Skydive Live\" untuk panggil instan 2× klik Power dari aplikasi mana saja.",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = ext.textSecondary
            )
        }

        // SAFETY, VOICE & APPEARANCE
        SectionLabel("Keamanan, Suara & Tampilan")
        MinimalCard {
            SettingToggleRow(
                title = "Konfirmasi Aksi Sensitif",
                subtitle = "Pil Hitung Mundur untuk Kirim/Posting & Konfirmasi Instan untuk Bayar/Transfer/Hapus",
                checked = config.confirmSensitiveActions,
                onCheckedChange = { v -> store.update { it.copy(confirmSensitiveActions = v) } }
            )
            if (config.confirmSensitiveActions) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(ext.surfaceElevated)
                        .padding(4.dp)
                ) {
                    listOf(2 to "2 dtk", 3 to "3 dtk (Standar)", 5 to "5 dtk").forEach { (sec, lbl) ->
                        BoxChip(
                            label = lbl,
                            selected = config.confirmCountdownSeconds == sec,
                            modifier = Modifier.weight(1f),
                            onClick = { store.update { it.copy(confirmCountdownSeconds = sec) } }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Balasan Suara TTS (Mode Classic)",
                subtitle = "Bacakan jawaban teks saat Mode Live sedang tidak aktif",
                checked = config.speakReplies,
                onCheckedChange = { v -> store.update { it.copy(speakReplies = v) } }
            )

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Bahasa Pengenalan Suara",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ext.surfaceElevated)
                    .padding(4.dp)
            ) {
                BoxChip(
                    label = "Bahasa Indonesia",
                    selected = config.speechLanguage == "id-ID",
                    modifier = Modifier.weight(1f),
                    onClick = { store.update { it.copy(speechLanguage = "id-ID") } }
                )
                BoxChip(
                    label = "English (US)",
                    selected = config.speechLanguage == "en-US",
                    modifier = Modifier.weight(1f),
                    onClick = { store.update { it.copy(speechLanguage = "en-US") } }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Tema Antarmuka",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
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
                style = MaterialTheme.typography.bodyMedium,
                color = LocalSkydiveColors.current.textSecondary,
                fontSize = 12.sp
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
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
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(
                width = if (selected) 1.dp else 0.dp,
                color = if (selected) ext.border else Color.Transparent,
                shape = RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else ext.textSecondary,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatGptOAuthLoginCard(
    oauthState: com.skydive.fold.core.llm.ChatGptAccountState,
    preferChatGptSplitBrain: Boolean,
    onSignInClick: () -> Unit,
    onCancelSignIn: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onSelectCatalogModel: (String) -> Unit,
    onTogglePreferSplitBrain: (Boolean) -> Unit,
    onSignOut: () -> Unit
) {
    val ext = LocalSkydiveColors.current
    MinimalCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (oauthState.isSignedIn) "Akun ChatGPT Terhubung ✨" else "Login Akun Langganan ChatGPT",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = oauthState.statusMessage,
                    fontSize = 12.5.sp,
                    color = when {
                        oauthState.isError -> SkydiveColors.Rose
                        oauthState.isSignedIn -> SkydiveColors.Emerald
                        else -> ext.textSecondary
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (oauthState.isSigningIn) {
            OutlinedButton(
                onClick = onCancelSignIn,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Batalkan Menunggu Login Browser")
            }
        } else if (!oauthState.isSignedIn) {
            Button(
                onClick = onSignInClick,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SkydiveColors.PipIrisButton,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = "Masuk dengan Akun ChatGPT (OAuth)",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Memakai kuota langganan akun ChatGPT-mu langsung (seperti Pip & Joyride) untuk otak visual, game, dan menggambar tanpa bayar saldo API OpenAI terpisah.",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = ext.textSecondary
            )
        } else {
            SettingToggleRow(
                title = "Split-Brain: Utamakan Otak ChatGPT untuk Agen & Game",
                subtitle = "Gemini Live tetap melayani suara 2-arah & wake-word 'Sky', sedangkan tugas rumit, game visual & menggambar langsung memakai ${oauthState.selectedModel}",
                checked = preferChatGptSplitBrain,
                onCheckedChange = onTogglePreferSplitBrain
            )

            if (oauthState.availableModels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Pilih Model ChatGPT Aktif:",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    oauthState.availableModels.take(10).forEach { m ->
                        val isSel = m.id.equals(oauthState.selectedModel, ignoreCase = true)
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSel) SkydiveColors.PipIrisButton else ext.surfaceElevated)
                                .border(
                                    1.dp,
                                    if (isSel) SkydiveColors.DarkAccent else ext.border,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable { onSelectCatalogModel(m.id) }
                                .padding(horizontal = 11.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = m.displayName,
                                fontSize = 12.sp,
                                fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSel) Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onRefreshCatalog,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Muat Model", fontSize = 12.5.sp)
                }
                OutlinedButton(
                    onClick = onSignOut,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Keluar Akun", fontSize = 12.5.sp, color = SkydiveColors.Rose)
                }
            }
        }
    }
}
