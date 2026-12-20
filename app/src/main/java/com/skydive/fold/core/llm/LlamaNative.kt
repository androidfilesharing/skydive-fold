package com.skydive.fold.core.llm

/**
 * JNI bridge to the official llama.cpp runtime compiled for Android arm64-v8a.
 * Native methods never log prompt text.
 */
internal object LlamaNative {
    @Volatile
    var loadedLibrary: Boolean = false
        private set

    init {
        loadedLibrary = runCatching {
            System.loadLibrary("skydive_llama")
            nativeAvailable()
        }.getOrDefault(false)
    }

    external fun nativeAvailable(): Boolean
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, nThreadsBatch: Int, nGpuLayers: Int): Int
    external fun nativeUnload()
    external fun nativeIsLoaded(): Boolean
    external fun nativeGpuActive(): Boolean
    external fun nativeCancel()
    external fun nativeResetCancel()
    external fun nativeGenerate(prompt: String, maxTokens: Int, temperature: Float): String
    external fun nativeApplyChatTemplate(system: String, user: String): String
}
