package com.skydive.fold.core.safety

import com.skydive.fold.core.perception.NodeRect
import com.skydive.fold.core.perception.UiNode
import com.skydive.fold.core.perception.UiTreePruner

/**
 * Shared sensitive-field detection used by every outbound capture path.
 * Pixel painting lives in [com.skydive.fold.core.perception.SetOfMarkRenderer];
 * this object decides which nodes/rects must be masked.
 */
object SensitiveFrameRedactor {

    fun sensitiveRectsFromNodes(nodes: List<UiNode>): List<NodeRect> {
        return nodes.filter { n ->
            n.isPassword ||
                UiTreePruner.isSensitiveSecretText(n.text, n.isPassword) ||
                UiTreePruner.isSensitiveSecretText(n.contentDescription, false) ||
                isSensitiveViewId(n.viewId)
        }.map { it.boundsNorm }
    }

    fun mergeRects(nodes: List<UiNode>, extra: List<NodeRect>): List<NodeRect> =
        (sensitiveRectsFromNodes(nodes) + extra).distinct()

    fun redactText(text: String, isPassword: Boolean = false): String =
        UiTreePruner.sanitizeSensitiveText(text, isPassword)

    fun isSensitiveViewId(viewId: String): Boolean {
        if (viewId.isBlank()) return false
        val id = viewId.substringAfterLast('/').lowercase()
        return SENSITIVE_VIEW_ID_HINTS.any { id.contains(it) }
    }

    private val SENSITIVE_VIEW_ID_HINTS = listOf(
        "password", "passwd", "otp", "pin_input", "pin_code", "cvv", "cvc",
        "card_number", "cardnumber", "passcode", "secret", "api_key", "token"
    )
}
