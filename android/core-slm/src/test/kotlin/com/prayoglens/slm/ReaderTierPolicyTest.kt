package com.prayoglens.slm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile

class ReaderTierPolicyTest {
    @TempDir lateinit var dir: File

    private fun model(name: String, mb: Long): File = File(dir, name).also { RandomAccessFile(it, "rw").use { f -> f.setLength(mb * 1024 * 1024) } }

    @Test
    fun twoToThreeGbPhonesNeverLoadAModel() {
        model("ncert-vlm-q4.litertlm", 900); model("qwen.litertlm", 600)
        val c = ReaderTierPolicy.choose(dir, ReaderMemory(totalMb = 2900, availableMb = 1500))
        assertEquals(ReaderTier.OCR_RULES, c.tier)
        assertNull(c.file)
        assertTrue("3500" in c.reason, c.reason)
    }

    @Test
    fun lowMemoryFlagForcesRulesEvenOnABigPhone() {
        model("ncert-vlm-q4.litertlm", 900)
        assertEquals(ReaderTier.OCR_RULES, ReaderTierPolicy.choose(dir, ReaderMemory(7800, 4000, lowMemory = true)).tier)
    }

    @Test
    fun fourToFiveGbPhonesUseTheCompactModelNotTheVlm() {
        val vlm = model("ncert-vlm-q4.litertlm", 900); val compact = model("qwen2.5-0.5b.litertlm", 600)
        val c = ReaderTierPolicy.choose(dir, ReaderMemory(4500, 2200))
        assertEquals(ReaderTier.OCR_COMPACT_LLM, c.tier)
        assertEquals(compact, c.file)
        assertTrue(vlm.exists())
    }

    @Test
    fun sixToEightGbPhonesUseTheVlmWhenItFits() {
        val vlm = model("ncert-vlm-q4.litertlm", 900); model("qwen2.5-0.5b.litertlm", 600)
        val c = ReaderTierPolicy.choose(dir, ReaderMemory(7800, 3500))
        assertEquals(ReaderTier.VLM, c.tier)
        assertEquals(vlm, c.file)
    }

    @Test
    fun aVlmThatDoesNotFitRightNowFallsBackToCompactThenRules() {
        model("ncert-vlm-q4.litertlm", 900); val compact = model("qwen2.5-0.5b.litertlm", 600)
        // 900 MB VLM needs ~1470 MB; with 700 MB reserved, 2000 MB free is too little, but 600 MB compact needs ~1080 MB.
        val tight = ReaderTierPolicy.choose(dir, ReaderMemory(7800, 2000))
        assertEquals(ReaderTier.OCR_COMPACT_LLM, tight.tier); assertEquals(compact, tight.file)
        val veryTight = ReaderTierPolicy.choose(dir, ReaderMemory(7800, 1200))
        assertEquals(ReaderTier.OCR_RULES, veryTight.tier)
    }

    @Test
    fun noModelFilesMeansRules() {
        assertEquals("no model file installed", ReaderTierPolicy.choose(dir, ReaderMemory(7800, 4000)).reason)
        assertEquals(ReaderTier.OCR_RULES, ReaderTierPolicy.choose(null, ReaderMemory(7800, 4000)).tier)
    }

    @Test
    fun theCoachNeverLoadsTheVlmFile() {
        model("ncert-vlm-q4.litertlm", 900)
        assertNull(ModelLocator.find(dir))
        val compact = model("qwen.litertlm", 100)
        assertEquals(compact, ModelLocator.find(dir))
        assertNotNull(ReaderTierPolicy.models(dir).firstOrNull { ReaderTierPolicy.isVlm(it) })
    }
}
