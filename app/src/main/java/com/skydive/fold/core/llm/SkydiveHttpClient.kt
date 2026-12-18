package com.skydive.fold.core.llm

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Process-wide shared OkHttpClient singleton.
 * All REST clients (GeminiClient, OpenAiCompatibleClient, Settings Test Connection) and
 * GeminiLiveEngine derive per-endpoint timeouts via [shared.newBuilder()] so they share ONE
 * Dispatcher thread pool and ONE ConnectionPool (zero leaked thread pools or BoringSSL buffers).
 */
object SkydiveHttpClient {
    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 3, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun evictIdleConnections() {
        runCatching { shared.connectionPool.evictAll() }
    }
}
