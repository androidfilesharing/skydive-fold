package com.skydive.fold

import com.skydive.fold.core.llm.DeviceHardwareProfiler
import com.skydive.fold.core.llm.GgufFitRating
import com.skydive.fold.core.llm.GgufFitScorer
import com.skydive.fold.core.llm.GgufHunterCatalog
import com.skydive.fold.core.llm.GgufHunterFilter
import com.skydive.fold.core.llm.GgufStorageGuard
import com.skydive.fold.core.llm.HuggingFaceGgufParser
import com.skydive.fold.core.llm.HuggingFaceHostAllowlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufModelHunterTest {

    @Test
    fun hardwareTiersAndFitScoringMatchRamBands() {
        assertEquals("3B–4B Q4_K_M", DeviceHardwareProfiler.recommendedTier(8.0))
        assertEquals("4B–8B Q4_K_M / Q5_K_M", DeviceHardwareProfiler.recommendedTier(12.0))
        assertEquals("Up to 8B Q5_K_M / Q6_K or 12B Q4_K_M", DeviceHardwareProfiler.recommendedTier(16.0))

        val mid = DeviceHardwareProfiler.fromMeasured(
            totalRamBytes = 8L * GB,
            availableRamBytes = 5L * GB,
            cpuCores = 8,
            primaryAbi = "arm64-v8a",
            freeStorageBytes = 20L * GB
        )
        assertTrue(mid.inferenceBudgetBytes > 0L)
        assertTrue(mid.inferenceBudgetBytes < mid.totalRamBytes)
        assertEquals(GgufFitRating.BEST_FIT, GgufFitScorer.rate(2_104_932_768L, mid))
        assertEquals(GgufFitRating.TOO_LARGE, GgufFitScorer.rate(12L * GB, mid))

        val high = DeviceHardwareProfiler.fromMeasured(
            totalRamBytes = 16L * GB,
            availableRamBytes = 10L * GB,
            cpuCores = 8,
            primaryAbi = "arm64-v8a",
            freeStorageBytes = 40L * GB
        )
        val ranked = GgufHunterCatalog.ranked(high, GgufHunterFilter.BEST_FIT)
        assertTrue(ranked.isNotEmpty())
        assertTrue(GgufHunterCatalog.ranked(high, GgufHunterFilter.UNCENSORED).all { it.uncensored })
        assertTrue(GgufHunterCatalog.models.any { it.repoId == "mradermacher/Huihui-Qwen3-4B-Instruct-2507-abliterated-GGUF" })
        assertTrue(GgufHunterCatalog.models.any { it.fileName == "Dolphin3.0-Llama3.1-8B-Q4_K_M.gguf" })
    }

    @Test
    fun flagshipTwelveGbPhoneKeepsFourToEightBModelsInBestFit() {
        val total = (10.8 * GB).toLong()
        val available = (4.2 * GB).toLong()
        val phone = DeviceHardwareProfiler.fromMeasured(
            totalRamBytes = total,
            availableRamBytes = available,
            cpuCores = 8,
            primaryAbi = "arm64-v8a",
            freeStorageBytes = (128.91 * GB).toLong()
        )
        val budgetGb = phone.inferenceBudgetBytes / GB.toDouble()
        assertTrue("budget was ${budgetGb} GB", budgetGb in 5.5..6.0)
        assertEquals("4B–8B Q4_K_M / Q5_K_M", phone.recommendedTier)

        val bestFit = GgufHunterCatalog.ranked(phone, GgufHunterFilter.BEST_FIT)
        assertTrue(bestFit.isNotEmpty())
        val names = bestFit.map { it.fileName }.toSet()
        assertTrue(names.contains("Huihui-Qwen3-4B-Instruct-2507-abliterated.Q4_K_M.gguf"))
        assertTrue(names.contains("Huihui-Qwen3-4B-Instruct-2507-abliterated.Q5_K_M.gguf"))
        assertTrue(names.contains("Qwen2.5-7B-Instruct-Q4_K_M.gguf"))
        assertTrue(names.contains("Dolphin3.0-Llama3.1-8B-Q4_K_M.gguf"))
        assertTrue(names.contains("mlabonne_Qwen3-8B-abliterated-Q4_K_M.gguf"))
        bestFit.forEach { model ->
            val rating = GgufFitScorer.rate(model.sizeBytes, phone)
            assertTrue(rating == GgufFitRating.BEST_FIT || rating == GgufFitRating.FITS)
        }
    }

    @Test
    fun huggingFaceParserKeepsSingleFileQuantsAndDropsShardsAndProjectors() {
        val search = """
            [{"id":"Qwen/Qwen2.5-3B-Instruct-GGUF","downloads":10,"likes":2}]
        """.trimIndent()
        val models = HuggingFaceGgufParser.parseSearch(search)
        assertEquals("Qwen/Qwen2.5-3B-Instruct-GGUF", models.single().repoId)

        val repo = """
            {"siblings":[
              {"rfilename":"qwen2.5-3b-instruct-q4_k_m.gguf","size":2104932768,"lfs":{"sha256":"abc","size":2104932768}},
              {"rfilename":"qwen2.5-3b-instruct-fp16-00001-of-00002.gguf","size":10},
              {"rfilename":"mmproj-model.gguf","size":10},
              {"rfilename":"README.md","size":10}
            ]}
        """.trimIndent()
        val files = HuggingFaceGgufParser.parseRepoFiles("Qwen/Qwen2.5-3B-Instruct-GGUF", repo)
        assertEquals(1, files.size)
        assertEquals("qwen2.5-3b-instruct-q4_k_m.gguf", files.single().fileName)
        assertEquals("abc", files.single().sha256)
        assertFalse(HuggingFaceGgufParser.isCompatibleGguf("model-00001-of-00003.gguf"))
        assertFalse(HuggingFaceGgufParser.isCompatibleGguf("mmproj-f16.gguf"))
        assertTrue(HuggingFaceGgufParser.isCompatibleGguf("Dolphin3.0-Llama3.1-8B-Q4_K_M.gguf"))
    }

    @Test
    fun downloadAllowlistAcceptsOfficialHuggingFaceHostsOnly() {
        assertTrue(HuggingFaceHostAllowlist.isAllowedHttpsUrl("https://huggingface.co/api/models"))
        assertTrue(HuggingFaceHostAllowlist.isAllowedHttpsUrl("https://cdn-lfs.huggingface.co/file"))
        assertTrue(HuggingFaceHostAllowlist.isAllowedHttpsUrl("https://us.aws.cdn.hf.co/xet-bridge-us/file"))
        assertTrue(HuggingFaceHostAllowlist.isAllowedHttpsUrl("https://cas-bridge.xethub.hf.co/file"))
        assertFalse(HuggingFaceHostAllowlist.isAllowedHttpsUrl("http://huggingface.co/file"))
        assertFalse(HuggingFaceHostAllowlist.isAllowedHttpsUrl("https://evil.example/file"))
        assertFalse(HuggingFaceHostAllowlist.isAllowedHost("hf.co.attacker.test"))
        assertFalse(HuggingFaceHostAllowlist.isAllowedHost("huggingface.co.evil.example"))
    }

    @Test
    fun storagePrecheckRequiresFileSizePlusMargin() {
        val size = 2_104_932_768L
        val needed = GgufStorageGuard.requiredBytes(size)
        assertTrue(needed > size)
        assertTrue(GgufStorageGuard.check(size, needed).ok)
        assertFalse(GgufStorageGuard.check(size, size).ok)
        assertFalse(GgufStorageGuard.check(0L, 10L * GB).ok)
    }

    companion object {
        private const val GB = 1024L * 1024L * 1024L
    }
}
