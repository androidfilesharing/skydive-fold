package com.skydive.fold.core.llm

import java.net.URI

/**
 * HTTPS allowlist for Hugging Face model search and GGUF downloads, including official CDN redirects.
 */
object HuggingFaceHostAllowlist {
    fun isAllowedHttpsUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase()?.trim('.') ?: return false
        return isAllowedHost(host)
    }

    fun isAllowedHost(host: String): Boolean {
        val clean = host.lowercase().trim().trim('.')
        if (clean.isBlank() || clean.contains("..")) return false
        if (clean == "huggingface.co" || clean == "hf.co") return true
        if (clean.endsWith(".huggingface.co") || clean.endsWith(".hf.co")) return true
        return false
    }
}
