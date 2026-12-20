package com.skydive.fold.core.llm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

data class DeviceHardwareSnapshot(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val cpuCores: Int,
    val primaryAbi: String,
    val freeStorageBytes: Long,
    val inferenceBudgetBytes: Long,
    val recommendedTier: String,
    val recommendedThreads: Int,
    val recommendedContextSize: Int,
    val lowMemory: Boolean = false
) {
    val totalRamGb: Double get() = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
    val availableRamGb: Double get() = availableRamBytes / (1024.0 * 1024.0 * 1024.0)
}

/**
 * Profiles RAM, CPU, ABI, and free storage, then derives a safe on-device inference budget.
 */
object DeviceHardwareProfiler {
    fun profile(context: Context): DeviceHardwareSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mem)
        val modelsDir = LocalGgufModelStore.modelsDir(context)
        val stat = StatFs(modelsDir.absolutePath)
        val freeStorage = stat.availableBlocksLong * stat.blockSizeLong
        return fromMeasured(
            totalRamBytes = mem.totalMem,
            availableRamBytes = mem.availMem,
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" },
            freeStorageBytes = freeStorage,
            lowMemory = mem.lowMemory
        )
    }

    fun fromMeasured(
        totalRamBytes: Long,
        availableRamBytes: Long,
        cpuCores: Int,
        primaryAbi: String,
        freeStorageBytes: Long,
        lowMemory: Boolean = false
    ): DeviceHardwareSnapshot {
        val budget = inferenceBudgetBytes(totalRamBytes, availableRamBytes, lowMemory)
        val ramGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val threads = recommendedThreads(cpuCores)
        val context = if (budget < 3L * GB) 2048 else 4096
        return DeviceHardwareSnapshot(
            totalRamBytes = totalRamBytes,
            availableRamBytes = availableRamBytes,
            cpuCores = cpuCores.coerceAtLeast(1),
            primaryAbi = primaryAbi,
            freeStorageBytes = freeStorageBytes.coerceAtLeast(0L),
            inferenceBudgetBytes = budget,
            recommendedTier = recommendedTier(ramGb),
            recommendedThreads = threads,
            recommendedContextSize = context,
            lowMemory = lowMemory
        )
    }

    fun inferenceBudgetBytes(
        totalRamBytes: Long,
        availableRamBytes: Long,
        lowMemory: Boolean = false
    ): Long {
        val ramGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val fraction = when {
            ramGb >= 9.5 -> 0.55
            ramGb >= 6.0 -> 0.45
            else -> 0.35
        }
        var budget = (totalRamBytes * fraction).toLong().coerceAtLeast(0L)
        if (lowMemory) {
            val reclaimable = (availableRamBytes * 0.70).toLong().coerceAtLeast(0L)
            budget = minOf(budget, reclaimable)
        }
        return budget
    }

    fun recommendedTier(totalRamGb: Double): String {
        return when {
            totalRamGb >= 14.5 -> "Up to 8B Q5_K_M / Q6_K or 12B Q4_K_M"
            totalRamGb >= 9.5 -> "4B–8B Q4_K_M / Q5_K_M"
            totalRamGb >= 6.0 -> "3B–4B Q4_K_M"
            else -> "1.5B–3B Q4_K_M"
        }
    }

    fun recommendedThreads(cpuCores: Int): Int {
        return (cpuCores - 1).coerceIn(2, 6)
    }

    fun formatGb(bytes: Long): String {
        return String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private const val GB = 1024L * 1024L * 1024L
}

enum class GgufFitRating(val label: String) {
    BEST_FIT("Best Fit"),
    FITS("Fits"),
    TIGHT("Tight on RAM"),
    TOO_LARGE("Too Large")
}

object GgufFitScorer {
    fun rate(fileSizeBytes: Long, snapshot: DeviceHardwareSnapshot): GgufFitRating {
        if (fileSizeBytes <= 0L) return GgufFitRating.TOO_LARGE
        val needed = estimatedRuntimeBytes(fileSizeBytes)
        return when {
            fileSizeBytes > snapshot.freeStorageBytes -> GgufFitRating.TOO_LARGE
            needed > snapshot.inferenceBudgetBytes * 12 / 10 -> GgufFitRating.TOO_LARGE
            needed > snapshot.inferenceBudgetBytes -> GgufFitRating.TIGHT
            matchesRecommendedTier(fileSizeBytes, snapshot) -> GgufFitRating.BEST_FIT
            else -> GgufFitRating.FITS
        }
    }

    fun score(fileSizeBytes: Long, snapshot: DeviceHardwareSnapshot, uncensored: Boolean, fast: Boolean): Int {
        val rating = rate(fileSizeBytes, snapshot)
        val base = when (rating) {
            GgufFitRating.BEST_FIT -> 100
            GgufFitRating.FITS -> 70
            GgufFitRating.TIGHT -> 35
            GgufFitRating.TOO_LARGE -> 0
        }
        val sizePenalty = (fileSizeBytes / (256L * 1024L * 1024L)).toInt().coerceAtMost(20)
        val fastBonus = if (fast && snapshot.totalRamGb < 10.0) 8 else 0
        val uncensoredBonus = if (uncensored) 1 else 0
        return (base - sizePenalty + fastBonus + uncensoredBonus).coerceAtLeast(0)
    }

    fun estimatedRuntimeBytes(fileSizeBytes: Long): Long {
        // Weights plus about 0.5–0.8 GB of KV-cache and runtime overhead.
        return fileSizeBytes + 640L * 1024L * 1024L
    }

    fun matchesRecommendedTier(fileSizeBytes: Long, snapshot: DeviceHardwareSnapshot): Boolean {
        val gb = snapshot.totalRamGb
        val sizeGb = fileSizeBytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb >= 14.5 -> sizeGb in 2.2..8.5
            gb >= 9.5 -> sizeGb in 2.2..5.4
            gb >= 6.0 -> sizeGb in 1.6..3.4
            else -> sizeGb <= 2.2
        }
    }
}

data class StorageCheckResult(
    val ok: Boolean,
    val message: String
)

object GgufStorageGuard {
    const val MIN_MARGIN_BYTES = 256L * 1024L * 1024L

    fun requiredBytes(fileSizeBytes: Long): Long {
        val margin = maxOf(MIN_MARGIN_BYTES, fileSizeBytes / 20)
        return fileSizeBytes + margin
    }

    fun check(fileSizeBytes: Long, freeStorageBytes: Long): StorageCheckResult {
        if (fileSizeBytes <= 0L) {
            return StorageCheckResult(false, "The model size is unknown.")
        }
        val needed = requiredBytes(fileSizeBytes)
        return if (freeStorageBytes >= needed) {
            StorageCheckResult(true, "Enough free storage.")
        } else {
            StorageCheckResult(
                false,
                "Need ${LocalGgufSettings.formatSize(needed)} free, but only ${LocalGgufSettings.formatSize(freeStorageBytes)} is available."
            )
        }
    }

    fun freeBytes(dir: File): Long {
        val stat = StatFs(dir.absolutePath)
        return stat.availableBlocksLong * stat.blockSizeLong
    }
}
