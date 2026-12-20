package com.skydive.fold.core.llm

/**
 * Plans llama.cpp prompt evaluation so each decode stays within n_batch and n_ctx.
 */
object LocalGgufBatchPlanner {
    const val DEFAULT_N_BATCH = 512

    fun chunkSizes(tokenCount: Int, nBatch: Int = DEFAULT_N_BATCH): List<Int> {
        if (tokenCount <= 0) return emptyList()
        val batch = nBatch.coerceAtLeast(1)
        val chunks = ArrayList<Int>()
        var remaining = tokenCount
        while (remaining > 0) {
            val chunk = minOf(batch, remaining)
            chunks += chunk
            remaining -= chunk
        }
        return chunks
    }

    fun usablePromptTokens(promptTokens: Int, maxTokens: Int, nCtx: Int): Int {
        val reserved = maxTokens.coerceAtLeast(1) + 4
        val budget = (nCtx - reserved).coerceAtLeast(8)
        return promptTokens.coerceAtMost(budget).coerceAtLeast(0)
    }
}
