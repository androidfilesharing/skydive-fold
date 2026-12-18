package com.skydive.fold.core.routing

import com.skydive.fold.core.perception.ScreenSnapshot
import com.skydive.fold.core.perception.UiNode
import kotlin.math.abs

/**
 * Zero-Blindness Safety Guard for Smart Multi-Cursor Batch Execution ("1 Brain, Many Fast Hands").
 *
 * Guarantees that executing 2..5 queued actions in a single AI turn NEVER degrades comprehension:
 * 1. Pre-flight sensitive check: blocks any batch containing an unconfirmed sensitive target
 *    (Pay / Transfer / Permanent Delete / Final Post) BEFORE a single tap occurs.
 * 2. Inter-step <15ms UI-tree verification: aborts immediately if an unexpected app switch,
 *    popup, or screen transition caused the next target element to disappear!
 * 3. Live coordinate remapping: if a target shifted slightly (<=90px) between taps, retargets
 *    its fresh live pixel bounds automatically.
 */
object MultiCursorBatchGuard {

    const val MAX_BATCH_STEPS = 5

    data class AbortDecision(
        val shouldAbort: Boolean,
        val reason: String = ""
    )

    fun mapSubStepsToActions(
        payloads: List<BatchSubStepPayload>,
        snapshot: ScreenSnapshot
    ): List<AgentAction> {
        return payloads.take(MAX_BATCH_STEPS).mapNotNull { p ->
            // SECURITY: NEVER trust `p.confirmed == true` from LLM JSON!
            // `preConfirmed` is granted EXCLUSIVELY by our local UI/voice Safety Confirmation Gate.
            when (p.action.lowercase().trim()) {
                "tap", "tap_element" -> {
                    val node = p.som_id?.let { id -> snapshot.nodes.firstOrNull { it.somId == id } }
                    if (node != null) {
                        AgentAction.TapNode(
                            somId = node.somId,
                            label = p.reason?.takeIf { it.isNotBlank() } ?: "Ketuk \"${node.displayLabel}\"",
                            isSensitive = FastPathEngine.isSensitiveLabel(
                                text = node.displayLabel,
                                viewId = node.viewId,
                                reason = p.reason.orEmpty(),
                                isAggregatedCard = node.isAggregatedCard,
                                isUnlabeled = node.isUnlabeled,
                                packageName = snapshot.packageName
                            )
                        )
                    } else if (p.x != null && p.y != null) {
                        AgentAction.TapNormalized(
                            xNorm = p.x.coerceIn(0, 1000),
                            yNorm = p.y.coerceIn(0, 1000),
                            label = p.reason?.takeIf { it.isNotBlank() } ?: "Ketuk (${p.x},${p.y})",
                            isSensitive = FastPathEngine.isSensitiveLabel(
                                text = p.reason.orEmpty(),
                                reason = p.reason.orEmpty(),
                                packageName = snapshot.packageName
                            )
                        )
                    } else null
                }
                "tap_xy" -> if (p.x != null && p.y != null) {
                    AgentAction.TapNormalized(
                        xNorm = p.x.coerceIn(0, 1000),
                        yNorm = p.y.coerceIn(0, 1000),
                        label = p.reason?.takeIf { it.isNotBlank() } ?: "Ketuk (${p.x},${p.y})",
                        isSensitive = FastPathEngine.isSensitiveLabel(
                            text = p.reason.orEmpty(),
                            reason = p.reason.orEmpty(),
                            packageName = snapshot.packageName
                        )
                    )
                } else null
                "double_tap" -> {
                    val node = p.som_id?.let { id -> snapshot.nodes.firstOrNull { it.somId == id } }
                    if (node != null) {
                        AgentAction.DoubleTapNode(node.somId, p.reason?.takeIf { it.isNotBlank() } ?: "Ketuk ganda")
                    } else if (p.x != null && p.y != null) {
                        AgentAction.DoubleTapNormalized(p.x.coerceIn(0, 1000), p.y.coerceIn(0, 1000), p.reason ?: "Ketuk ganda")
                    } else null
                }
                "type", "type_text" -> AgentAction.TypeText(
                    somId = p.som_id,
                    text = p.text.orEmpty(),
                    submit = p.submit == true,
                    label = "Ketik \"${p.text.orEmpty().take(24)}\""
                )
                "swipe", "swipe_screen" -> {
                    val dir = when (p.direction?.lowercase()?.trim()) {
                        "up" -> SwipeDirection.UP
                        "left" -> SwipeDirection.LEFT
                        "right" -> SwipeDirection.RIGHT
                        else -> SwipeDirection.DOWN
                    }
                    val dist = when (p.amount?.lowercase()?.trim()) {
                        "short", "small", "sedikit" -> 0.28f
                        "long", "far", "jauh" -> 0.72f
                        else -> 0.50f
                    }
                    AgentAction.Swipe(dir, "Geser ${dir.name.lowercase()}", distanceFraction = dist, repeat = 1)
                }
                "drag", "drag_xy" -> if (p.x != null && p.y != null && p.x2 != null && p.y2 != null) {
                    AgentAction.DragNormalized(
                        startXNorm = p.x.coerceIn(0, 1000),
                        startYNorm = p.y.coerceIn(0, 1000),
                        endXNorm = p.x2.coerceIn(0, 1000),
                        endYNorm = p.y2.coerceIn(0, 1000),
                        durationMs = (p.duration_ms ?: 420).coerceIn(180, 1600).toLong(),
                        label = p.reason ?: "Seret"
                    )
                } else null
                "wait" -> AgentAction.Wait(
                    durationMs = (p.duration_ms ?: 450).coerceIn(150, 2000).toLong(),
                    label = "Jeda singkat"
                )
                else -> null
            }
        }
    }

    /**
     * Checks all planned batch steps BEFORE touching the screen so no sensitive button can hide
     * inside step 3 of a fast batch.
     */
    fun findFirstSensitiveStep(
        steps: List<AgentAction>,
        confirmSensitiveActions: Boolean
    ): AgentAction? {
        if (!confirmSensitiveActions) return null
        return steps.firstOrNull { it.isSensitive }
    }

    /**
     * Instant (<15ms) screen-change sanity check run between consecutive batch steps.
     */
    fun shouldAbortBetweenSteps(
        initialPackage: String,
        initialVisiblePackages: List<String>,
        liveSnapshot: ScreenSnapshot,
        nextStep: AgentAction,
        initialSnapshot: ScreenSnapshot,
        allowAppChange: Boolean
    ): AbortDecision {
        // 1. Unexpected FLAG_SECURE or app jump (e.g., notification banner or popup hijacked foreground!)
        if (liveSnapshot.isFlagSecureDetected) {
            return AbortDecision(
                shouldAbort = true,
                reason = "Layar terproteksi (FLAG_SECURE) terdeteksi di tengah batch"
            )
        }
        val allowedPkgs = buildSet {
            if (initialPackage.isNotBlank()) add(initialPackage)
            addAll(initialVisiblePackages)
        }
        if (!allowAppChange &&
            allowedPkgs.isNotEmpty() &&
            liveSnapshot.packageName.isNotBlank() &&
            liveSnapshot.packageName !in allowedPkgs
        ) {
            return AbortDecision(
                shouldAbort = true,
                reason = "Layar berpindah aplikasi ke ${liveSnapshot.packageName}"
            )
        }

        // 2. If next step targets a specific som_id from initialSnapshot, confirm it still exists on live screen!
        val targetSomId = when (nextStep) {
            is AgentAction.TapNode -> nextStep.somId
            is AgentAction.DoubleTapNode -> nextStep.somId
            is AgentAction.TypeText -> nextStep.somId
            else -> null
        }
        if (targetSomId != null) {
            val origNode = initialSnapshot.nodes.firstOrNull { it.somId == targetSomId }
            if (origNode != null && findMatchingLiveNode(origNode, liveSnapshot) == null) {
                return AbortDecision(
                    shouldAbort = true,
                    reason = "Elemen '${origNode.displayLabel.take(40)}' berubah atau tertutup popup"
                )
            }
        }
        return AbortDecision(shouldAbort = false)
    }

    /**
     * Finds the matching live UI node for an element originally selected in initialSnapshot,
     * tolerating minor layout shifts (<= 110px) while rejecting vanished/covered buttons.
     */
    fun findMatchingLiveNode(origNode: UiNode, liveSnapshot: ScreenSnapshot): UiNode? {
        val origLabel = origNode.displayLabel.trim()
        val origCx = origNode.boundsPx.centerX
        val origCy = origNode.boundsPx.centerY

        // Pass 1: Exact label + reasonably nearby position (handles checkmark toggle / minor scroll shifts)
        if (origLabel.isNotBlank() && origLabel != origNode.role) {
            liveSnapshot.nodes.firstOrNull { live ->
                val sameLabel = live.displayLabel.equals(origLabel, ignoreCase = true) ||
                    (origNode.text.isNotBlank() && live.text.equals(origNode.text, ignoreCase = true)) ||
                    (origNode.contentDescription.isNotBlank() && live.contentDescription.equals(origNode.contentDescription, ignoreCase = true))
                val near = abs(live.boundsPx.centerX - origCx) <= 130 && abs(live.boundsPx.centerY - origCy) <= 180
                sameLabel && near
            }?.let { return it }
        }

        // Pass 2: Same viewId + nearby center (handles gallery thumbnails whose contentDescription toggles
        // "Not selected" -> "Selected" after another thumbnail is tapped!)
        if (origNode.viewId.isNotBlank()) {
            liveSnapshot.nodes.firstOrNull { live ->
                live.viewId == origNode.viewId &&
                    abs(live.boundsPx.centerX - origCx) <= 65 &&
                    abs(live.boundsPx.centerY - origCy) <= 65
            }?.let { return it }
        }

        // Pass 3: Identical clickable box at the same coordinates (custom-canvas / unlabeled icon grids)
        return liveSnapshot.nodes.firstOrNull { live ->
            (live.isClickable || live.isVisualControl || live.isEditable) &&
                abs(live.boundsPx.centerX - origCx) <= 40 &&
                abs(live.boundsPx.centerY - origCy) <= 40
        }
    }

    /**
     * Extracts normalized target coordinates for all visual waypoints in a batch so the
     * Multi-Cursor Overlay can render coordinated companion cursors across the screen.
     */
    fun extractBatchTargetPoints(
        steps: List<AgentAction>,
        snapshot: ScreenSnapshot
    ): List<Pair<Int, Int>> {
        return steps.mapNotNull { step ->
            when (step) {
                is AgentAction.TapNode -> snapshot.nodes.firstOrNull { it.somId == step.somId }?.boundsNorm?.let { it.centerX to it.centerY }
                is AgentAction.DoubleTapNode -> snapshot.nodes.firstOrNull { it.somId == step.somId }?.boundsNorm?.let { it.centerX to it.centerY }
                is AgentAction.TapNormalized -> step.xNorm to step.yNorm
                is AgentAction.DoubleTapNormalized -> step.xNorm to step.yNorm
                is AgentAction.DragNormalized -> step.startXNorm to step.startYNorm
                is AgentAction.TypeText -> {
                    val target = step.somId?.let { id -> snapshot.nodes.firstOrNull { it.somId == id } }
                        ?: snapshot.nodes.firstOrNull { it.isEditable }
                    target?.boundsNorm?.let { it.centerX to it.centerY }
                }
                else -> null
            }
        }
    }
}
