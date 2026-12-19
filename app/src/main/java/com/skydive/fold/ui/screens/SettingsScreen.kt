package com.skydive.fold.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.skydive.fold.MediaProjectionPermissionActivity
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentConfig
import com.skydive.fold.core.config.ThemePreference
import com.skydive.fold.core.llm.GeminiClient
import com.skydive.fold.core.shizuku.ShizukuStatus
import com.skydive.fold.service.SkydiveLiveForegroundService
import com.skydive.fold.service.WakeWordForegroundService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Skydive Fold 4.0 — Ultra-Clean Single-Engine Settings Screen (Google Gemini Live + Layer 0 Local).
 */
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
                text = "Setelan Skydive",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "Mesin tunggal Google Gemini Live (WebRTC + WebSocket fallback)",
                style = MaterialTheme.typography.bodyMedium,
                color = ext.textSecondary
            )
        }

        // 1. GOOGLE GEMINI LIVE (SINGLE ENGINE)
        SectionLabel("Google Gemini Live (Single Engine)")
        MinimalCard {
            var draftKey by remember(config.geminiApiKey) { mutableStateOf(config.geminiApiKey) }
            LaunchedEffect(draftKey) {
                if (draftKey == config.geminiApiKey) return@LaunchedEffect
                delay(280L)
                store.update { it.copy(geminiApiKey = draftKey.trim()) }
            }

            OutlinedTextField(
                value = draftKey,
                onValueChange = { draftKey = it },
                label = { Text("Google Gemini API Key") },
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
            OutlinedButton(
                onClick = {
                    val key = draftKey.trim().ifBlank { config.geminiApiKey.trim() }
                    if (key.isBlank()) {
                        testOk = false
                        testMsg = "Gemini API Key masih kosong."
                        return@OutlinedButton
                    }
                    testOk = null
                    testMsg = "Menguji koneksi Google Gemini..."
                    scope.launch {
                        val (ok, msg) = GeminiClient(
                            baseUrl = AgentConfig.GEMINI_BASE_URL,
                            apiKey = key,
                            modelId = config.activeClassicModelId
                        ).testConnection()
                        testOk = ok
                        testMsg = msg
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Tes Koneksi Gemini")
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

            Spacer(modifier = Modifier.height(14.dp))
            SettingToggleRow(
                title = "Mode WebRTC Native (1 Koneksi Tunggal)",
                subtitle = "Streaming suara Opus AEC + video layar langsung lewat WebRTC (otomatis fallback ke WebSocket jika API key Free Tier belum mendukung)",
                checked = config.enableLiveWebRtc,
                onCheckedChange = { v -> store.update { it.copy(enableLiveWebRtc = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            Text("Suara Asisten Sky", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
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

        // 2. PENGLIHATAN, KURSOR 2-JARI & PRIVASI
        SectionLabel("Penglihatan, Kursor 2-Jari & Privasi")
        MinimalCard {
            SettingToggleRow(
                title = "Mata Real-Time Layar (MediaProjection)",
                subtitle = if (projectionActive) "Aktif · Streaming visual real-time tanpa jeda"
                else "Minta izin 1× saat Live untuk melihat layar & game secara real-time",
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
                OutlinedButton(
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
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (projectionActive) "Matikan Mata Real-Time" else "Aktifkan Mata Real-Time Sekarang", fontSize = 12.5.sp)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Foto Jendela Murni Android 14+",
                subtitle = "Gunakan takeScreenshotOfWindow agar Orb tidak ikut terfoto saat MediaProjection mati",
                checked = config.enableWindowOnlyScreenshot,
                onCheckedChange = { v -> store.update { it.copy(enableWindowOnlyScreenshot = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Kursor 3D Halus & Multi-Touch 2 Jari",
                subtitle = "Animasi kursor meluncur (1 jari + zoom/ketuk 2 jari bersamaan)",
                checked = config.enableGlidingCursor,
                onCheckedChange = { v -> store.update { it.copy(enableGlidingCursor = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Auto-Kecilkan Volume Video Saat Live",
                subtitle = "Turunkan volume media sementara tanpa mem-pause video agar mic tetap jernih",
                checked = config.autoDuckMediaDuringLive,
                onCheckedChange = { v -> store.update { it.copy(autoDuckMediaDuringLive = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Privacy Shield & Konfirmasi Sensitif",
                subtitle = "Sensor OTP/password otomatis & minta konfirmasi sebelum bayar/transfer/hapus",
                checked = config.confirmSensitiveActions,
                onCheckedChange = { v -> store.update { it.copy(confirmSensitiveActions = v, enablePrivacyRedaction = v) } }
            )
        }

        // 3. LAYER 0, SHIZUKU & WAKE WORD (OPSIONAL)
        SectionLabel("Utilitas Lokal & Akselerator (Opsional)")
        MinimalCard {
            SettingToggleRow(
                title = "Layer 0: Fast-Path Lokal (Rp 0)",
                subtitle = "Volume, senter, alarm, timer, kalkulator & buka app instan (<0,2 dtk)",
                checked = config.enableFastPath,
                onCheckedChange = { v -> store.update { it.copy(enableFastPath = v) } }
            )

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Mode Turbo Shizuku (${shizukuStatus.label})",
                subtitle = "Akselerator sistem opsional tanpa root (otomatis fallback ke Aksesibilitas jika mati)",
                checked = config.enableShizukuBackend,
                onCheckedChange = { v ->
                    store.update { it.copy(enableShizukuBackend = v) }
                    if (v) shizukuBridge.refreshAndAutoBind() else shizukuBridge.unbindQuietly()
                }
            )
            if (config.enableShizukuBackend) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        when (shizukuBridge.refreshStatus()) {
                            ShizukuStatus.PERMISSION_REQUIRED -> shizukuBridge.requestPermission()
                            ShizukuStatus.STOPPED -> shizukuBridge.openShizukuApp(ctx)
                            else -> shizukuBridge.refreshAndAutoBind()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Periksa / Hubungkan Shizuku", fontSize = 12.5.sp)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            SettingToggleRow(
                title = "Wake Word Offline \"Halo Sky\"",
                subtitle = "Ucapkan \"Halo Sky\" / \"Hey Sky\" kapan saja — tanpa mengganggu pemutar video",
                checked = config.enableWakeWord,
                onCheckedChange = { enabled ->
                    store.update { it.copy(enableWakeWord = enabled) }
                    if (enabled) WakeWordForegroundService.start(ctx) else WakeWordForegroundService.stop(ctx)
                }
            )

            if (config.enableWakeWord) {
                Spacer(modifier = Modifier.height(12.dp))
                SettingToggleRow(
                    title = "Minta Perekaman Layar Saat \"Halo Sky\"",
                    subtitle = "Performa maksimal <2 ms 800px lewat MediaProjection (matikan untuk 100% tanpa sentuh)",
                    checked = config.requireProjectionOnWakeWord,
                    onCheckedChange = { enabled ->
                        store.update { it.copy(requireProjectionOnWakeWord = enabled) }
                    }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(intent) }.onFailure {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Jadikan Asisten Digital Default (0% Baterai)", fontSize = 12.5.sp)
            }
        }

        // 4. TAMPILAN
        SectionLabel("Tampilan")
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
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(if (selected) 1.dp else 0.dp, if (selected) ext.border else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else ext.textSecondary,
            maxLines = 1
        )
    }
}
