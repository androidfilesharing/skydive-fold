package com.skydive.fold.core.live

data class GeminiLiveVoiceChoice(
    val id: String,
    val label: String
)

/**
 * Gemini Live voice IDs stay unchanged for the API. Settings shows short English labels.
 */
object GeminiLiveVoices {
    val choices: List<GeminiLiveVoiceChoice> = listOf(
        GeminiLiveVoiceChoice("Aoede", "Warm"),
        GeminiLiveVoiceChoice("Puck", "Upbeat"),
        GeminiLiveVoiceChoice("Kore", "Clear"),
        GeminiLiveVoiceChoice("Fenrir", "Deep")
    )

    fun idForStored(raw: String): String {
        val clean = raw.trim()
        choices.firstOrNull { it.id.equals(clean, ignoreCase = true) }?.let { return it.id }
        choices.firstOrNull { it.label.equals(clean, ignoreCase = true) }?.let { return it.id }
        return choices.first().id
    }
}
