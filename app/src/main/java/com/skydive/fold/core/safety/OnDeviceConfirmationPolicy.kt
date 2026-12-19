package com.skydive.fold.core.safety

import com.skydive.fold.core.device.BankingAppDetector
import com.skydive.fold.core.routing.ActionRiskLevel
import com.skydive.fold.core.routing.AgentAction
import com.skydive.fold.core.routing.FastPathEngine
import java.util.Locale

/**
 * On-device confirmation policy. Model-supplied `confirmed` / `sensitive` flags are ignored.
 * Risk is decided from the active package, target text / contentDescription / viewId, and action type.
 */
object OnDeviceConfirmationPolicy {

    data class TargetContext(
        val packageName: String = "",
        val text: String = "",
        val contentDescription: String = "",
        val viewId: String = "",
        val actionType: String = "",
        val reason: String = "",
        val isAggregatedCard: Boolean = false,
        val isUnlabeled: Boolean = false,
        val extraSensitivePackages: Set<String> = emptySet()
    )

    fun classify(ctx: TargetContext): ActionRiskLevel {
        val pkg = ctx.packageName.trim()
        if (pkg.isNotBlank() && BankingAppDetector.isSensitiveApp(pkg, ctx.extraSensitivePackages)) {
            val action = ctx.actionType.lowercase(Locale.ROOT)
            if (action in FINANCIAL_OR_OUTBOUND_ACTIONS || looksOutboundOrDestructive(ctx)) {
                return ActionRiskLevel.HIGH_HARD_CONFIRM
            }
        }

        val combinedLabel = listOf(ctx.text, ctx.contentDescription)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { ctx.reason }

        val risk = FastPathEngine.classifyActionRisk(
            text = combinedLabel,
            viewId = ctx.viewId,
            reason = ctx.reason,
            isAggregatedCard = ctx.isAggregatedCard,
            isUnlabeled = ctx.isUnlabeled,
            packageName = pkg
        )
        if (risk != ActionRiskLevel.NONE) return risk

        val action = ctx.actionType.lowercase(Locale.ROOT)
        if (action in setOf("type_submit", "submit", "send") && looksOutboundOrDestructive(ctx)) {
            return ActionRiskLevel.HIGH_HARD_CONFIRM
        }
        return ActionRiskLevel.NONE
    }

    fun requiresExplicitConfirmation(ctx: TargetContext): Boolean =
        classify(ctx) != ActionRiskLevel.NONE

    fun classifyAction(
        action: AgentAction,
        packageName: String,
        targetText: String = "",
        contentDescription: String = "",
        viewId: String = "",
        extraSensitivePackages: Set<String> = emptySet()
    ): ActionRiskLevel {
        val actionType = when (action) {
            is AgentAction.TapNode, is AgentAction.TapNormalized -> "tap"
            is AgentAction.LongPressNode, is AgentAction.LongPressNormalized -> "long_press"
            is AgentAction.DoubleTapNode, is AgentAction.DoubleTapNormalized -> "double_tap"
            is AgentAction.TypeText -> if (action.submit) "type_submit" else "type"
            is AgentAction.LaunchDeepIntent -> "deep_action"
            is AgentAction.DeviceControl -> "device_control"
            else -> action::class.simpleName.orEmpty()
        }
        return classify(
            TargetContext(
                packageName = packageName,
                text = targetText.ifBlank { action.label },
                contentDescription = contentDescription,
                viewId = viewId,
                actionType = actionType,
                reason = action.label,
                extraSensitivePackages = extraSensitivePackages
            )
        )
    }

    /**
     * Model flags must never skip confirmation. This helper exists so call sites can
     * document that they discarded untrusted booleans.
     */
    @Suppress("UNUSED_PARAMETER")
    fun ignoreModelFlags(modelConfirmed: Boolean?, modelSensitive: Boolean?) {
        // Intentionally unused: confirmation is decided only on-device.
    }

    private fun looksOutboundOrDestructive(ctx: TargetContext): Boolean {
        val blob = "${ctx.text} ${ctx.contentDescription} ${ctx.reason} ${ctx.viewId} ${ctx.actionType}"
            .lowercase(Locale.ROOT)
        return OUTBOUND_OR_DESTRUCTIVE.any { blob.contains(it) }
    }

    private val FINANCIAL_OR_OUTBOUND_ACTIONS = setOf(
        "tap", "long_press", "double_tap", "type_submit", "submit", "send", "deep_action"
    )

    private val OUTBOUND_OR_DESTRUCTIVE = listOf(
        "send", "post", "publish", "buy", "pay", "transfer", "delete", "checkout",
        "purchase", "wire", "submit"
    )
}
