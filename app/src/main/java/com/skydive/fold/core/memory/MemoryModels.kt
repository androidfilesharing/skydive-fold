package com.skydive.fold.core.memory

import kotlinx.serialization.Serializable

enum class ExecutionTier(val badge: String) {
    LOCAL_FAST("LOCAL"),
    LOCAL_NPU("NPU 4B"),
    LOCAL_GGUF("GGUF"),
    CLOUD_FRONTIER("CLOUD"),
    CLOUD_FALLBACK("FALLBACK"),
    CLOUD_VISUAL_FALLBACK("UI-TARS")
}

@Serializable
data class PlanStep(
    val title: String,
    val done: Boolean = false
)

@Serializable
data class StepSummary(
    val stepIndex: Int,
    val tier: String,
    val actionSummary: String,
    val outcome: String,
    val latencyMs: Long,
    val thought: String = "",
    val packageName: String = "",
    val screenChanged: Boolean = true,
    val uiDiffNote: String = ""
)

data class WorkingMemoryState(
    val goal: String = "",
    val plan: List<PlanStep> = emptyList(),
    val stepSummaries: List<StepSummary> = emptyList(),
    val totalStepsExecuted: Int = 0,
    val rolledArchiveSummary: String = "",
    val unchangedStateStreak: Int = 0,
    val lastFingerprint: String = ""
)

data class UserFact(
    val id: Long = 0,
    val key: String,
    val value: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class AppPlaybook(
    val packageName: String,
    val appLabel: String,
    val notes: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class TaskRecord(
    val id: Long = 0,
    val goal: String,
    val status: String,
    val dominantTier: ExecutionTier,
    val stepsCount: Int,
    val totalLatencyMs: Long,
    val estimatedCostUsd: Double,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class SessionSummary(
    val id: Long = 0,
    val summary: String,
    val appsUsed: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class LearnedSkill(
    val id: Long = 0,
    val name: String,
    val appPackage: String = "",
    val triggerKeywords: String = "",
    val steps: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)
