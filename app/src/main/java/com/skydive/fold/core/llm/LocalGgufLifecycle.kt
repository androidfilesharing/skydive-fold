package com.skydive.fold.core.llm

enum class LocalGgufLoadState {
    UNSELECTED,
    SELECTED,
    LOADING,
    LOADED,
    UNLOADED,
    ERROR
}

data class LocalGgufRuntimeStatus(
    val state: LocalGgufLoadState = LocalGgufLoadState.UNSELECTED,
    val fileName: String = "",
    val sizeBytes: Long = 0L,
    val message: String = "",
    val gpuActive: Boolean = false
) {
    val isLoaded: Boolean get() = state == LocalGgufLoadState.LOADED
}

/**
 * Pure model-selection and load/unload state used by Settings and unit tests.
 */
class LocalGgufLifecycle {
    var status: LocalGgufRuntimeStatus = LocalGgufRuntimeStatus()
        private set

    fun select(fileName: String, sizeBytes: Long) {
        status = if (fileName.isBlank()) {
            LocalGgufRuntimeStatus()
        } else {
            LocalGgufRuntimeStatus(
                state = LocalGgufLoadState.SELECTED,
                fileName = fileName,
                sizeBytes = sizeBytes,
                message = "Ready to load"
            )
        }
    }

    fun beginLoad() {
        if (status.fileName.isBlank()) {
            status = status.copy(state = LocalGgufLoadState.ERROR, message = "Select a .gguf model first.")
            return
        }
        status = status.copy(state = LocalGgufLoadState.LOADING, message = "Loading model…")
    }

    fun markLoaded(gpuActive: Boolean) {
        status = status.copy(
            state = LocalGgufLoadState.LOADED,
            gpuActive = gpuActive,
            message = if (gpuActive) "Loaded with GPU offload" else "Loaded on CPU"
        )
    }

    fun markUnloaded(reason: String = "Unloaded") {
        status = if (status.fileName.isBlank()) {
            LocalGgufRuntimeStatus()
        } else {
            status.copy(
                state = LocalGgufLoadState.UNLOADED,
                gpuActive = false,
                message = reason
            )
        }
    }

    fun markError(message: String) {
        status = status.copy(state = LocalGgufLoadState.ERROR, gpuActive = false, message = message)
    }

    fun clear() {
        status = LocalGgufRuntimeStatus()
    }
}
