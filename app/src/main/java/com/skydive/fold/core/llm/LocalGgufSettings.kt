package com.skydive.fold.core.llm

import com.skydive.fold.core.config.AgentConfig

/**
 * Safe defaults and validation for on-device GGUF inference on flagship arm64 phones.
 */
object LocalGgufSettings {
    const val DEFAULT_CONTEXT_SIZE = 4096
    const val DEFAULT_THREADS = 4
    const val DEFAULT_MAX_TOKENS = 384
    const val DEFAULT_TEMPERATURE = 0.2f
    const val DEFAULT_GPU_LAYERS = 0
    const val ON_DEVICE_UI_CHAR_BUDGET = 2500
    const val ON_DEVICE_UI_ELEMENT_BUDGET = 60
    const val ON_DEVICE_STEP_TIMEOUT_MS = 180_000L

    const val MIN_CONTEXT_SIZE = 512
    const val MAX_CONTEXT_SIZE = 8192
    const val MIN_THREADS = 1
    const val MAX_THREADS = 8
    const val MIN_MAX_TOKENS = 32
    const val MAX_MAX_TOKENS = 1024
    const val MIN_TEMPERATURE = 0.0f
    const val MAX_TEMPERATURE = 1.5f
    const val MIN_GPU_LAYERS = 0
    const val MAX_GPU_LAYERS = 99

    fun isGgufFileName(name: String): Boolean {
        val clean = name.trim().lowercase()
        return clean.endsWith(".gguf") && !clean.contains("..") && !clean.contains('/') && !clean.contains('\\')
    }

    fun looksLikeGgufMagic(header: ByteArray): Boolean {
        if (header.size < 4) return false
        return header[0] == 'G'.code.toByte() &&
            header[1] == 'G'.code.toByte() &&
            header[2] == 'U'.code.toByte() &&
            header[3] == 'F'.code.toByte()
    }

    fun recommendedThreads(cores: Int): Int {
        val safeCores = cores.coerceAtLeast(1)
        return minOf(6, maxOf(4, safeCores / 2)).coerceAtMost(MAX_THREADS)
    }

    fun recommendedBatchThreads(cores: Int): Int {
        return minOf(6, cores.coerceAtLeast(1)).coerceAtMost(MAX_THREADS)
    }

    fun sanitize(config: AgentConfig): AgentConfig {
        return config.copy(
            localContextSize = config.localContextSize.coerceIn(MIN_CONTEXT_SIZE, MAX_CONTEXT_SIZE),
            localThreads = config.localThreads.coerceIn(MIN_THREADS, MAX_THREADS),
            localMaxTokens = config.localMaxTokens.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS),
            localTemperature = config.localTemperature.coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE),
            localGpuLayers = config.localGpuLayers.coerceIn(MIN_GPU_LAYERS, MAX_GPU_LAYERS)
        )
    }

    fun validate(config: AgentConfig): List<String> {
        val errors = mutableListOf<String>()
        if (config.provider != LlmProviderKind.ON_DEVICE_GGUF) return errors
        if (config.localGgufModelPath.isBlank()) {
            errors += "Select a .gguf model file."
        } else if (!isGgufFileName(config.localGgufFileName.ifBlank { config.localGgufModelPath.substringAfterLast('/') })) {
            errors += "The selected model must be a .gguf file."
        }
        if (config.localContextSize !in MIN_CONTEXT_SIZE..MAX_CONTEXT_SIZE) {
            errors += "Context size must be between $MIN_CONTEXT_SIZE and $MAX_CONTEXT_SIZE."
        }
        if (config.localThreads !in MIN_THREADS..MAX_THREADS) {
            errors += "CPU threads must be between $MIN_THREADS and $MAX_THREADS."
        }
        if (config.localMaxTokens !in MIN_MAX_TOKENS..MAX_MAX_TOKENS) {
            errors += "Max tokens must be between $MIN_MAX_TOKENS and $MAX_MAX_TOKENS."
        }
        if (config.localTemperature !in MIN_TEMPERATURE..MAX_TEMPERATURE) {
            errors += "Temperature must be between $MIN_TEMPERATURE and $MAX_TEMPERATURE."
        }
        if (config.localGpuLayers !in MIN_GPU_LAYERS..MAX_GPU_LAYERS) {
            errors += "GPU layers must be between $MIN_GPU_LAYERS and $MAX_GPU_LAYERS."
        }
        if (config.localMmprojFileName.isNotBlank() && !isGgufFileName(config.localMmprojFileName)) {
            errors += "The optional projector must be a .gguf file."
        }
        return errors
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "Unknown size"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(java.util.Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(java.util.Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
