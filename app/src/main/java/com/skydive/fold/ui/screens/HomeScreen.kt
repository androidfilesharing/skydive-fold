package com.skydive.fold.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skydive.fold.SkydiveApp
import com.skydive.fold.core.config.AgentMode
import com.skydive.fold.core.shizuku.ShizukuStatus
import com.skydive.fold.service.SkydiveAccessibilityService
import com.skydive.fold.ui.components.MinimalCard
import com.skydive.fold.ui.components.PermissionRow
import com.skydive.fold.ui.components.SectionLabel
import com.skydive.fold.ui.components.SkyMood
import com.skydive.fold.ui.components.SkyStorybookPortraitCard
import com.skydive.fold.ui.components.StatusBadge
import com.skydive.fold.ui.theme.LocalSkydiveColors
import com.skydive.fold.ui.theme.SkydiveColors
import com.skydive.fold.ui.theme.SkydiveIcons

data class PermissionSnapshot(
    val accessibilityGranted: Boolean,
    val micGranted: Boolean,
    val notificationsGranted: Boolean = true,
    val hardwareShortcutActive: Boolean = false
)

@Composable
fun HomeScreen(
    permissions: PermissionSnapshot,
    isExpandedScreen: Boolean,
    onToggleOverlay: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotifPermission: () -> Unit = {},
    onOpenAppInfo: () -> Unit,
    onGoToSettings: () -> Unit
) {
    val ctx = LocalContext.current
    val config by SkydiveApp.instance.configStore.config.collectAsState()
    val uiState by SkydiveApp.instance.orchestrator.uiState.collectAsState()
    val geometry by SkydiveApp.instance.foldDisplayManager.geometry.collectAsState()
    val accessibilityConnected by SkydiveAccessibilityService.isConnected.collectAsState()
    val orbVisible by SkydiveAccessibilityService.isOverlayVisible.collectAsState()
    val liveState by SkydiveApp.instance.liveEngine.state.collectAsState()
    val shizukuStatus by SkydiveApp.instance.shizukuBridge.status.collectAsState()
    val projectionActive by SkydiveApp.instance.mediaProjectionEngine.isActive.collectAsState()

    val effectivePermissions = permissions.copy(accessibilityGranted = accessibilityConnected)
    val homeMood = SkyMood.resolve(uiState.phase, liveState.status, false)
    val brainBadge = buildString {
        append(config.provider.label)
        if (liveState.isActive && liveState.transport.badge.isNotBlank()) {
            append(" · ${liveState.transport.badge}")
        }
        if (projectionActive) append(" · Screen")
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isExpandedScreen) 28.dp else 18.dp, vertical = 16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                Text(
                    text = "Skydive Fold",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = buildString {
                        append("Multi-provider agent · 2-finger multi-touch")
                        if (shizukuStatus == ShizukuStatus.READY) append(" · Shizuku")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalSkydiveColors.current.textSecondary
                )
            }
            StatusBadge(
                label = geometry.posture.label,
                color = if (liveState.isActive) SkydiveColors.Sky else if (orbVisible) SkydiveColors.Emerald else MaterialTheme.colorScheme.primary
            )
        }

        SkyStorybookPortraitCard(
            mood = homeMood,
            statusTitle = when {
                liveState.isActive && liveState.aiTranscript.isNotBlank() && liveState.aiTranscript != "Ready" -> liveState.aiTranscript
                liveState.isActive -> "Live is on — speak or tap the Orb to interrupt"
                !config.hasInferenceReady -> com.skydive.fold.core.routing.ProviderLaunchPolicy.readinessStatus(config)
                config.hasInferenceReady -> com.skydive.fold.core.routing.ProviderLaunchPolicy.readinessStatus(config)
                else -> homeMood.greetingBubble
            },
            brainLabel = brainBadge
        )

        HeroControlCard(
            orbVisible = orbVisible,
            liveActive = liveState.isActive,
            liveReady = config.hasInferenceReady || config.hasGeminiLiveReady,
            geminiLiveReady = config.hasGeminiLiveReady,
            setupHint = com.skydive.fold.core.routing.ProviderLaunchPolicy.setupHint(config),
            readinessStatus = com.skydive.fold.core.routing.ProviderLaunchPolicy.readinessStatus(config),
            orbHint = com.skydive.fold.core.routing.ProviderLaunchPolicy.orbHint(config),
            readyToLaunch = effectivePermissions.accessibilityGranted,
            hardwareShortcutActive = effectivePermissions.hardwareShortcutActive,
            mode = uiState.mode,
            onModeChange = { SkydiveApp.instance.orchestrator.setMode(it) },
            onToggleLive = {
                if (!orbVisible && effectivePermissions.accessibilityGranted) onToggleOverlay()
                if (config.hasGeminiLiveReady) {
                    SkydiveApp.instance.liveEngine.toggleLiveSession(launcherContext = ctx)
                } else {
                    SkydiveAccessibilityService.instance?.launchProviderSummon(launcherContext = ctx)
                }
            },
            onToggleOverlay = onToggleOverlay,
            onEnterBankingMode = { SkydiveAccessibilityService.enterBankingMode() },
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onGoToSettings = onGoToSettings
        )

        ReadinessChecklistCard(
            permissions = effectivePermissions,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onRequestMicPermission = onRequestMicPermission,
            onRequestNotifPermission = onRequestNotifPermission
        )

        QuickExamplesCard(
            onRunCommand = { cmd ->
                if (!orbVisible && effectivePermissions.accessibilityGranted) onToggleOverlay()
                if (liveState.isActive) {
                    SkydiveApp.instance.liveEngine.sendUserText(cmd)
                } else {
                    SkydiveApp.instance.orchestrator.submitCommand(cmd)
                }
            }
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun HeroControlCard(
    orbVisible: Boolean,
    liveActive: Boolean,
    liveReady: Boolean,
    geminiLiveReady: Boolean,
    setupHint: String,
    readinessStatus: String,
    orbHint: String,
    readyToLaunch: Boolean,
    hardwareShortcutActive: Boolean,
    mode: AgentMode,
    onModeChange: (AgentMode) -> Unit,
    onToggleLive: () -> Unit,
    onToggleOverlay: () -> Unit,
    onEnterBankingMode: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGoToSettings: () -> Unit
) {
    val ext = LocalSkydiveColors.current

    MinimalCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                ) {
                    Icon(SkydiveIcons.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                }
                Column {
                    Text(
                        text = when {
                            liveActive -> "Skydive Live is on"
                            else -> readinessStatus
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = orbHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StatusBadge(
                label = if (liveActive) "LIVE ON" else if (orbVisible) "ORB ON" else "IDLE",
                color = if (liveActive) SkydiveColors.Sky else if (orbVisible) SkydiveColors.Emerald else ext.textSecondary
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(RoundedCornerShape(14.dp))
                .background(ext.surfaceElevated)
                .padding(4.dp)
        ) {
            ModeSegmentButton("Action", "Direct control", SkydiveIcons.TouchApp, mode == AgentMode.ACTION, Modifier.weight(1f).fillMaxHeight()) {
                onModeChange(AgentMode.ACTION)
            }
            ModeSegmentButton("Guidance", "Guided highlight", SkydiveIcons.Visibility, mode == AgentMode.GUIDANCE, Modifier.weight(1f).fillMaxHeight()) {
                onModeChange(AgentMode.GUIDANCE)
            }
        }

        if (geminiLiveReady && readyToLaunch) {
            Spacer(modifier = Modifier.height(14.dp))
            com.skydive.fold.ui.components.SkydiveFilledButton(
                onClick = onToggleLive,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (liveActive) SkydiveColors.Rose else SkydiveColors.Sky,
                    contentColor = if (liveActive) Color.White else Color(0xFF04131A)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(if (liveActive) SkydiveIcons.Stop else SkydiveIcons.Mic, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(modifier = Modifier.width(8.dp))
                com.skydive.fold.ui.components.SkydiveButtonLabel(
                    text = if (liveActive) "Stop Skydive Live" else "Start Skydive Live",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        com.skydive.fold.ui.components.SkydiveFilledButton(
            onClick = onToggleOverlay,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (orbVisible) SkydiveColors.Rose else MaterialTheme.colorScheme.primary,
                contentColor = if (orbVisible) Color.White else MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(if (orbVisible) SkydiveIcons.Stop else SkydiveIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(19.dp))
            Spacer(modifier = Modifier.width(8.dp))
            com.skydive.fold.ui.components.SkydiveButtonLabel(
                text = when {
                    orbVisible -> "Hide Skydive Orb"
                    readyToLaunch -> "Show Skydive Orb"
                    else -> "Turn on Accessibility first"
                },
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.5.sp
            )
        }

        if (readyToLaunch) {
            Spacer(modifier = Modifier.height(10.dp))
            com.skydive.fold.ui.components.SkydiveOutlinedButton(
                onClick = onEnterBankingMode,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(SkydiveIcons.Security, contentDescription = null, tint = SkydiveColors.Amber, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                com.skydive.fold.ui.components.SkydiveButtonLabel(
                    text = if (hardwareShortcutActive) "Banking Safe Mode (hardware shortcut ready)" else "Banking Safe Mode (one-tap pause)",
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp
                )
            }
        }

        if (!liveReady && setupHint.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SkydiveColors.Amber.copy(alpha = 0.12f))
                    .clickable(onClick = onGoToSettings)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(
                    text = setupHint,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open", color = SkydiveColors.Amber, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun ModeSegmentButton(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ext = LocalSkydiveColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
            .border(if (selected) 1.dp else 0.dp, if (selected) ext.border else Color.Transparent, RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) MaterialTheme.colorScheme.primary else ext.textSecondary, modifier = Modifier.size(18.dp))
        Column {
            Text(title, fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = ext.textSecondary)
        }
    }
}

@Composable
private fun ReadinessChecklistCard(
    permissions: PermissionSnapshot,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestNotifPermission: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Device readiness")
        MinimalCard {
            PermissionRow(
                icon = SkydiveIcons.AccessibilityNew,
                title = "Accessibility service",
                subtitle = "One-finger and two-finger control plus the floating Orb",
                granted = permissions.accessibilityGranted,
                onClick = onOpenAccessibilitySettings
            )
            PermissionRow(
                icon = SkydiveIcons.Mic,
                title = "Microphone access",
                subtitle = "Two-way Live voice from the Orb in any app",
                granted = permissions.micGranted,
                onClick = onRequestMicPermission
            )
            if (!permissions.notificationsGranted) {
                PermissionRow(
                    icon = SkydiveIcons.Info,
                    title = "Notification permission",
                    subtitle = "Keeps Live and Banking Safe Mode stable on Android 16",
                    granted = false,
                    onClick = onRequestNotifPermission
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickExamplesCard(onRunCommand: (String) -> Unit) {
    val ext = LocalSkydiveColors.current
    val samples = listOf(
        "Turn up the volume",
        "Turn on the flashlight",
        "Check storage",
        "Calculate 150000 times 15",
        "Find nearby coffee on Maps"
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Quick try (Layer 0)")
        MinimalCard {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                samples.forEach { sample ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(ext.surfaceElevated)
                            .border(1.dp, ext.border, RoundedCornerShape(12.dp))
                            .clickable { onRunCommand(sample) }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Text(sample, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}
