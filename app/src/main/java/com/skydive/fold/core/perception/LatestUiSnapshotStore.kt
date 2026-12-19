package com.skydive.fold.core.perception

/**
 * Process-wide latest UI snapshot used to redact outbound frames on every capture path.
 */
object LatestUiSnapshotStore {
    @Volatile
    var nodes: List<UiNode> = emptyList()

    @Volatile
    var extraSensitiveRects: List<NodeRect> = emptyList()

    @Volatile
    var packageName: String = ""

    fun update(snapshot: ScreenSnapshot) {
        nodes = snapshot.nodes
        extraSensitiveRects = snapshot.extraSensitiveRects
        packageName = snapshot.packageName
    }
}
