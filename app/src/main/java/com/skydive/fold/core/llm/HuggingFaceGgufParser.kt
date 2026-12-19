package com.skydive.fold.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class HfModelSummary(
    val repoId: String,
    val downloads: Long = 0L,
    val likes: Long = 0L
)

data class HfGgufFile(
    val repoId: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String? = null
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/main/$fileName"
}

object HuggingFaceGgufParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseSearch(raw: String): List<HfModelSummary> {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val array = root as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                ?: obj["modelId"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            HfModelSummary(
                repoId = id,
                downloads = obj["downloads"]?.jsonPrimitive?.longOrNull ?: 0L,
                likes = obj["likes"]?.jsonPrimitive?.longOrNull ?: 0L
            )
        }
    }

    fun parseRepoFiles(repoId: String, raw: String): List<HfGgufFile> {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val siblings = root["siblings"]?.jsonArray ?: return emptyList()
        return siblings.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj["rfilename"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (!isCompatibleGguf(name)) return@mapNotNull null
            val lfs = obj["lfs"] as? JsonObject
            val size = lfs?.get("size")?.jsonPrimitive?.longOrNull
                ?: obj["size"]?.jsonPrimitive?.longOrNull
                ?: 0L
            val sha = lfs?.get("sha256")?.jsonPrimitive?.contentOrNull
                ?: lfs?.get("oid")?.jsonPrimitive?.contentOrNull
            HfGgufFile(repoId = repoId, fileName = name, sizeBytes = size, sha256 = sha)
        }
    }

    fun isCompatibleGguf(fileName: String): Boolean {
        val clean = fileName.trim()
        val lower = clean.lowercase()
        if (!lower.endsWith(".gguf")) return false
        if (lower.contains("mmproj")) return false
        if (clean.contains("..") || clean.contains('/') || clean.contains('\\')) return false
        // Skip split shards such as model-00001-of-00002.gguf
        if (Regex("""-\d{5}-of-\d{5}\.gguf$""", RegexOption.IGNORE_CASE).containsMatchIn(clean)) return false
        return true
    }
}
