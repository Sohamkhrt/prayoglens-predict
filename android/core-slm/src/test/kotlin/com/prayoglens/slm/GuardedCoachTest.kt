package com.prayoglens.slm

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/** Scripted stand-in for the model. */
private class FakeEngine(
    private val answer: String = "",
    private val failure: Exception? = null,
) : SlmEngine {
    override val kind = CoachMode.ON_DEVICE_MODEL
    var loaded = false; private set
    var closed = false; private set
    var resets = 0; private set
    var generated = 0; private set
    override val isLoaded get() = loaded
    override suspend fun load(): SlmLoadReport { loaded = true; return SlmLoadReport(1234) }
    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration {
        generated++
        failure?.let { throw it }
        answer.split(" ").forEach { onChunk("$it ") }
        return SlmGeneration(answer, 800, 40, 18.5, true)
    }
    override fun resetConversation() { resets++ }
    override fun close() { closed = true; loaded = false }
}

class GuardedCoachTest {
    private val payload = TestResults.bouncePayload
    private fun coach(model: SlmEngine?, hot: Boolean = false, telemetry: InMemoryCoachTelemetry = InMemoryCoachTelemetry()) =
        GuardedCoach(model, thermal = { hot }, telemetry = telemetry) to telemetry

    @Test
    fun withoutAModelFileTheTemplateCoachAnswersAndSaysSo() = runBlocking {
        val (c, t) = coach(null)
        val r = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, r.mode)
        assertEquals(FallbackReason.MODEL_NOT_INSTALLED, r.reason)
        assertEquals("Grounded template coach — model file not installed yet", r.badge)
        assertTrue(r.text.contains("restitution") || r.text.contains("energy"))
        assertEquals(1, t.fallbacks.size)
    }

    @Test
    fun anAccurateModelAnswerIsShownWithItsSpeed() = runBlocking {
        val engine = FakeEngine("Nature kept 61% of the height each bounce. What happens to the gaps between bounces?")
        val (c, t) = coach(engine)
        var chunks = 0
        val r = c.coach(payload, CoachLanguage.ENGLISH) { chunks = it }
        assertEquals(CoachMode.ON_DEVICE_MODEL, r.mode)
        assertEquals(FallbackReason.NONE, r.reason)
        assertEquals("On-device AI coach", r.badge)
        assertEquals(18.5, r.tokensPerSecond)
        assertEquals(1234L, r.loadTimeMs)
        assertTrue(chunks > 5)
        assertTrue(t.catches.isEmpty() && t.fallbacks.isEmpty())
    }

    @Test
    fun aHallucinatedNumberIsCaughtLoggedAndReplacedByTheGroundedText() = runBlocking {
        val engine = FakeEngine("The ball lost 55% energy loss at every bounce, so think about the floor.")
        val (c, t) = coach(engine)
        val r = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, r.mode)
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, r.reason)
        assertFalse(r.text.contains("55"))
        assertTrue(r.text.contains("39%"))
        assertEquals(listOf("55"), t.catches.single().offending)
        assertTrue(t.catches.single().modelText.contains("55%"))
    }

    @Test
    fun criticalThermalStatusSkipsTheModelAndUnloadsIt() = runBlocking {
        val engine = FakeEngine("Nature kept 61% of the height.")
        val (c, _) = coach(engine, hot = true)
        val r = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(FallbackReason.THERMAL_CRITICAL, r.reason)
        assertEquals(0, engine.generated)
        assertTrue(engine.closed)
    }

    @Test
    fun modelFailuresAndEmptyOutputFallBack() = runBlocking {
        val (c1, _) = coach(FakeEngine(failure = IllegalStateException("native crash")))
        assertEquals(FallbackReason.MODEL_ERROR, c1.coach(payload, CoachLanguage.ENGLISH).reason)
        val (c2, _) = coach(FakeEngine("   "))
        assertEquals(FallbackReason.MODEL_ERROR, c2.coach(payload, CoachLanguage.ENGLISH).reason)
    }

    @Test
    fun anAbstainedMeasurementNeverReachesTheModel() = runBlocking {
        val engine = FakeEngine("The restitution was 0.78.")
        val (c, _) = coach(engine)
        val r = c.coach(TestResults.payload(TestResults.bounce(confidence = 0.2)), CoachLanguage.ENGLISH)
        assertEquals(FallbackReason.LOW_CONFIDENCE, r.reason)
        assertEquals(0, engine.generated)
        assertFalse(r.text.any { it.isDigit() })
    }

    @Test
    fun retestReleasesTheKvCacheButKeepsTheModelLoaded() = runBlocking {
        val engine = FakeEngine("Nature kept 61% of the height.")
        val (c, _) = coach(engine)
        c.coach(payload, CoachLanguage.ENGLISH)
        c.releaseKvCache()
        assertEquals(1, engine.resets)
        assertTrue(engine.loaded && !engine.closed)
        c.close()
        assertTrue(engine.closed)
    }

    @Test
    fun hindiTemplateAnswersInDevanagariWithGroundedNumbers() = runBlocking {
        val (c, _) = coach(null)
        val r = c.coach(payload, CoachLanguage.HINDI)
        assertEquals(CoachLanguage.HINDI, r.language)
        assertTrue(r.text.any { it in 'ऀ'..'ॿ' })
        assertTrue(r.text.contains("39%"))
    }

    @Test
    fun templateCoachIsInstant() {
        val coach = GroundedDeterministicCoach()
        repeat(50) { coach.coach(payload, CoachLanguage.ENGLISH) } // warm up
        val t0 = System.nanoTime()
        repeat(200) { coach.coach(payload, CoachLanguage.HINDI); coach.coach(payload, CoachLanguage.ENGLISH) }
        val perCallMs = (System.nanoTime() - t0) / 1e6 / 400
        assertTrue(perCallMs < 10.0, "took $perCallMs ms per reply")
    }

    @Test
    fun promptCarriesOnlyTheWhitelistedNumbers() {
        val p = SlmPromptBuilder.build(payload, CoachLanguage.HINDI)
        assertTrue(p.system.contains("ONLY the numbers"))
        assertTrue(p.system.contains("Hindi"))
        assertTrue(p.user.contains("restitutionE: 0.78"))
        assertTrue(p.user.contains("energyLossPct: 39%"))
        val none = SlmPromptBuilder.build(TestResults.payload(TestResults.bounce(confidence = 0.2)), CoachLanguage.ENGLISH)
        assertTrue(none.user.contains("do not say any numbers"))
    }

    @Test
    fun modelLocatorIgnoresSmallAndWrongFiles() {
        val dir = Files.createTempDirectory("models").toFile()
        try {
            assertEquals(null, ModelLocator.find(dir))
            File(dir, "notes.txt").writeText("hi")
            File(dir, "tiny.litertlm").writeText("not a model")
            assertEquals(null, ModelLocator.find(dir))
            val big = File(dir, "qwen2.5-1.5b.litertlm")
            RandomAccessFile(big, "rw").use { it.setLength(60L * 1024 * 1024) }
            assertEquals(big.name, ModelLocator.find(dir)?.name)
            assertEquals(null, ModelLocator.find(File(dir, "missing")))
            assertEquals(null, ModelLocator.find(null))
        } finally {
            dir.deleteRecursively()
        }
    }
}
