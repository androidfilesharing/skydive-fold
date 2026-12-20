package com.skydive.fold.core.llm

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object HuggingFaceGgufClient {
    private const val TAG = "GgufHunter"

    private val http: OkHttpClient = SkydiveHttpClient.shared.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url.toString()
            if (!HuggingFaceHostAllowlist.isAllowedHttpsUrl(url)) {
                throw IOException("Blocked untrusted download host")
            }
            chain.proceed(chain.request())
        }
        .build()

    suspend fun search(query: String): List<HfModelSummary> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val url = "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=15"
        val raw = get(url)
        HuggingFaceGgufParser.parseSearch(raw)
    }

    suspend fun listRepoFiles(repoId: String): List<HfGgufFile> = withContext(Dispatchers.IO) {
        val safeRepo = repoId.trim().trim('/')
        if (safeRepo.isBlank() || safeRepo.contains("..")) {
            throw IOException("Invalid model repository.")
        }
        val url = "https://huggingface.co/api/models/$safeRepo?blobs=true"
        val raw = get(url)
        HuggingFaceGgufParser.parseRepoFiles(safeRepo, raw)
    }

    fun httpClient(): OkHttpClient = http

    private fun get(url: String): String {
        if (!HuggingFaceHostAllowlist.isAllowedHttpsUrl(url)) {
            throw IOException("Blocked untrusted host")
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "SkydiveFold-GgufHunter")
            .get()
            .build()
        http.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                Log.w(TAG, "Hugging Face request failed code=${resp.code}")
                throw IOException("Hugging Face request failed (${resp.code})")
            }
            return body
        }
    }
}
