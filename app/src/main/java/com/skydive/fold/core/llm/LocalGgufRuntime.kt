package com.skydive.fold.core.llm

import android.content.ComponentCallbacks2
import android.util.Log
import com.skydive.fold.core.config.AgentConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-wide owner of the on-device GGUF model. Unloads on request, low memory, and shutdown.
 */
object LocalGgufRuntime {
    private const val TAG = "LocalGgufRuntime"

    private val mutex = Mutex()
    private val lifecycle = LocalGgufLifecycle()
    private val _status = MutableStateFlow(LocalGgufRuntimeStatus())
    val status: StateFlow<LocalGgufRuntimeStatus> = _status.asStateFlow()

    @Volatile
    private var loadedPath: String = ""

    @Volatile
    private var loadedSignature: String = ""

    fun syncSelection(config: AgentConfig) {
        if (config.localGgufFileName.isBlank()) {
            if (!lifecycle.status.isLoaded) {
                lifecycle.clear()
                publish()
            }
            return
        }
        if (lifecycle.status.fileName != config.localGgufFileName ||
            lifecycle.status.sizeBytes != config.localGgufSizeBytes
        ) {
            if (lifecycle.status.isLoaded && loadedPath != config.localGgufModelPath) {
                unload("Model changed")
            }
            if (!lifecycle.status.isLoaded) {
                lifecycle.select(config.localGgufFileName, config.localGgufSizeBytes)
                publish()
            }
        }
    }

    suspend fun load(config: AgentConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val sanitized = LocalGgufSettings.sanitize(config)
            val errors = LocalGgufSettings.validate(sanitized)
            if (errors.isNotEmpty()) {
                lifecycle.markError(errors.first())
                publish()
                return@withLock false to errors.first()
            }
            val modelFile = File(sanitized.localGgufModelPath)
            if (!modelFile.isFile) {
                lifecycle.markError("The selected GGUF file is missing.")
                publish()
                return@withLock false to "The selected GGUF file is missing."
            }
            if (!LlamaNative.loadedLibrary) {
                lifecycle.markError("The on-device llama.cpp runtime is unavailable.")
                publish()
                return@withLock false to "The on-device llama.cpp runtime is unavailable."
            }

            lifecycle.select(sanitized.localGgufFileName, sanitized.localGgufSizeBytes)
            lifecycle.beginLoad()
            publish()

            val signature = signatureOf(sanitized)
            if (LlamaNative.nativeIsLoaded() && loadedSignature == signature) {
                lifecycle.markLoaded(LlamaNative.nativeGpuActive())
                publish()
                return@withLock true to lifecycle.status.message
            }

            val cores = Runtime.getRuntime().availableProcessors()
            val threads = if (sanitized.localInferenceCustomized) {
                sanitized.localThreads
            } else {
                LocalGgufSettings.recommendedThreads(cores)
            }
            val batchThreads = LocalGgufSettings.recommendedBatchThreads(cores)
            val rc = LlamaNative.nativeLoad(
                sanitized.localGgufModelPath,
                sanitized.localContextSize,
                threads,
                batchThreads,
                sanitized.localGpuLayers
            )
            if (rc != 0) {
                loadedPath = ""
                loadedSignature = ""
                lifecycle.markError("Could not load the GGUF model.")
                publish()
                Log.w(TAG, "GGUF load failed rc=$rc")
                return@withLock false to "Could not load the GGUF model."
            }
            loadedPath = sanitized.localGgufModelPath
            loadedSignature = signature
            lifecycle.markLoaded(LlamaNative.nativeGpuActive())
            publish()
            true to lifecycle.status.message
        }
    }

    fun unload(reason: String = "Unloaded") {
        runCatching { LlamaNative.nativeCancel() }
        runCatching { LlamaNative.nativeUnload() }
        loadedPath = ""
        loadedSignature = ""
        lifecycle.markUnloaded(reason)
        publish()
        Log.i(TAG, "GGUF runtime unloaded")
    }

    fun cancelGeneration() {
        runCatching { LlamaNative.nativeCancel() }
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            cancelGeneration()
            unload("Unloaded to free memory")
        }
    }

    fun onShutdown() {
        cancelGeneration()
        unload("Unloaded on shutdown")
    }

    suspend fun generate(config: AgentConfig, prompt: String): String = withContext(Dispatchers.IO) {
        val sanitized = LocalGgufSettings.sanitize(config)
        if (!LlamaNative.loadedLibrary) {
            throw IllegalStateException("The on-device llama.cpp runtime is unavailable.")
        }
        if (!LlamaNative.nativeIsLoaded() || loadedSignature != signatureOf(sanitized)) {
            val (ok, msg) = load(sanitized)
            if (!ok) throw IllegalStateException(msg)
        }
        coroutineContext.ensureActive()
        LlamaNative.nativeResetCancel()
        val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
            if (cause != null) {
                LlamaNative.nativeCancel()
            }
        }
        try {
            LlamaNative.nativeGenerate(
                prompt,
                sanitized.localMaxTokens,
                sanitized.localTemperature
            )
        } finally {
            cancelHandle.dispose()
        }
    }

    fun applyChatTemplate(systemPrompt: String, userPrompt: String): String {
        return if (LlamaNative.loadedLibrary && LlamaNative.nativeIsLoaded()) {
            runCatching { LlamaNative.nativeApplyChatTemplate(systemPrompt, userPrompt) }
                .getOrElse { LocalGgufPromptFormatter.chatMl(systemPrompt, userPrompt) }
        } else {
            LocalGgufPromptFormatter.chatMl(systemPrompt, userPrompt)
        }
    }

    fun isLoaded(): Boolean = runCatching { LlamaNative.loadedLibrary && LlamaNative.nativeIsLoaded() }.getOrDefault(false)

    private fun signatureOf(config: AgentConfig): String {
        return listOf(
            config.localGgufModelPath,
            config.localContextSize,
            config.localThreads,
            config.localGpuLayers
        ).joinToString("|")
    }

    private fun publish() {
        _status.value = lifecycle.status
    }
}
