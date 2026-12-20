package com.skydive.fold.core.llm

enum class GgufHunterFilter { ALL, BEST_FIT, FAST, UNCENSORED }

data class CuratedGgufModel(
    val title: String,
    val repoId: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val paramsBillions: Double,
    val quant: String,
    val uncensored: Boolean,
    val fast: Boolean,
    val summary: String
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/main/$fileName"

    fun asHfFile(): HfGgufFile = HfGgufFile(repoId, fileName, sizeBytes, sha256)
}

/**
 * Curated GGUF catalog verified against the live Hugging Face API.
 */
object GgufHunterCatalog {
    val models: List<CuratedGgufModel> = listOf(
        CuratedGgufModel(
            title = "Qwen2.5 1.5B Instruct",
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            sizeBytes = 1_117_320_736L,
            sha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            paramsBillions = 1.5,
            quant = "Q4_K_M",
            uncensored = false,
            fast = true,
            summary = "Compact official instruct model for lower-RAM phones."
        ),
        CuratedGgufModel(
            title = "Qwen2.5 3B Instruct",
            repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            sizeBytes = 2_104_932_768L,
            sha256 = "626b4a6678b86442240e33df819e00132d3ba7dddfe1cdc4fbb18e0a9615c62d",
            paramsBillions = 3.0,
            quant = "Q4_K_M",
            uncensored = false,
            fast = true,
            summary = "Balanced compact instruct model for 6–8 GB devices."
        ),
        CuratedGgufModel(
            title = "Huihui Qwen3 4B Instruct Abliterated",
            repoId = "mradermacher/Huihui-Qwen3-4B-Instruct-2507-abliterated-GGUF",
            fileName = "Huihui-Qwen3-4B-Instruct-2507-abliterated.Q4_K_M.gguf",
            sizeBytes = 2_497_281_312L,
            sha256 = "b1324e2f1bd2e0610d591f54f93e38d90b187f69d1f215f4cace349eade678d7",
            paramsBillions = 4.0,
            quant = "Q4_K_M",
            uncensored = true,
            fast = true,
            summary = "Fast non-thinking uncensored 4B instruct model."
        ),
        CuratedGgufModel(
            title = "Huihui Qwen3 4B Instruct Abliterated Q5",
            repoId = "mradermacher/Huihui-Qwen3-4B-Instruct-2507-abliterated-GGUF",
            fileName = "Huihui-Qwen3-4B-Instruct-2507-abliterated.Q5_K_M.gguf",
            sizeBytes = 2_889_514_272L,
            sha256 = "3b50bafc887098d7112b065f0d3c87ad093b779d438a7378a10676230383e6e8",
            paramsBillions = 4.0,
            quant = "Q5_K_M",
            uncensored = true,
            fast = false,
            summary = "Higher-quality uncensored 4B quant for roomier devices."
        ),
        CuratedGgufModel(
            title = "Qwen2.5 7B Instruct",
            repoId = "bartowski/Qwen2.5-7B-Instruct-GGUF",
            fileName = "Qwen2.5-7B-Instruct-Q4_K_M.gguf",
            sizeBytes = 4_683_074_240L,
            sha256 = "65b8fcd92af6b4fefa935c625d1ac27ea29dcb6ee14589c55a8f115ceaaa1423",
            paramsBillions = 7.0,
            quant = "Q4_K_M",
            uncensored = false,
            fast = false,
            summary = "Standard 7B instruct model for 10 GB+ phones."
        ),
        CuratedGgufModel(
            title = "Qwen2.5 7B Instruct Q5",
            repoId = "bartowski/Qwen2.5-7B-Instruct-GGUF",
            fileName = "Qwen2.5-7B-Instruct-Q5_K_M.gguf",
            sizeBytes = 5_444_831_936L,
            sha256 = "2e998d7e181c8756c5ffc55231b9ee1cdc9d3acec4245d6e27d32bd8e738c474",
            paramsBillions = 7.0,
            quant = "Q5_K_M",
            uncensored = false,
            fast = false,
            summary = "Higher-quality 7B quant for 12 GB+ devices."
        ),
        CuratedGgufModel(
            title = "Dolphin 3.0 Llama 3.1 8B",
            repoId = "dphn/Dolphin3.0-Llama3.1-8B-GGUF",
            fileName = "Dolphin3.0-Llama3.1-8B-Q4_K_M.gguf",
            sizeBytes = 4_920_745_856L,
            sha256 = "4c001f29d4edbd9327a6df8e16e2b7907a64e0e31b0a7abe9c779a96773f304e",
            paramsBillions = 8.0,
            quant = "Q4_K_M",
            uncensored = true,
            fast = false,
            summary = "Uncensored 8B model for higher-RAM phones."
        ),
        CuratedGgufModel(
            title = "Qwen3 8B Abliterated",
            repoId = "bartowski/mlabonne_Qwen3-8B-abliterated-GGUF",
            fileName = "mlabonne_Qwen3-8B-abliterated-Q4_K_M.gguf",
            sizeBytes = 5_027_784_288L,
            sha256 = "361557e69ad101ee22b1baf427283b7ddcf81bc7532b8cee8ac2c6b4d1b81ead",
            paramsBillions = 8.0,
            quant = "Q4_K_M",
            uncensored = true,
            fast = false,
            summary = "Abliterated Qwen3 8B for higher-RAM phones."
        )
    )

    fun ranked(snapshot: DeviceHardwareSnapshot, filter: GgufHunterFilter): List<CuratedGgufModel> {
        val filtered = models.filter { model ->
            when (filter) {
                GgufHunterFilter.ALL -> true
                GgufHunterFilter.BEST_FIT -> GgufFitScorer.rate(model.sizeBytes, snapshot) == GgufFitRating.BEST_FIT
                GgufHunterFilter.FAST -> model.fast
                GgufHunterFilter.UNCENSORED -> model.uncensored
            }
        }
        return filtered.sortedByDescending { GgufFitScorer.score(it.sizeBytes, snapshot, it.uncensored, it.fast) }
    }
}
