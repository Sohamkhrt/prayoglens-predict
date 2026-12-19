package com.prayoglens.predict

import com.prayoglens.ncert.NcertSolverBridge
import com.prayoglens.ncert.QuestionSolveRequest
import com.prayoglens.ncert.VlmJsonParser
import com.prayoglens.ncert.VlmParseResult
import com.prayoglens.predict.handoff.ScanPhaseGate
import com.prayoglens.predict.metrics.ScanMetricsRecorder
import com.prayoglens.predict.scan.NcertPipeline
import com.prayoglens.predict.scan.NcertScanResult
import com.prayoglens.predict.scan.OcrResult
import com.prayoglens.predict.scan.QuestionReader
import com.prayoglens.predict.scan.ScanController
import com.prayoglens.predict.scan.ScanImage
import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.slm.CoachMode
import com.prayoglens.slm.ExtractionResult
import com.prayoglens.slm.GuardedCoach
import com.prayoglens.slm.NcertExplainer
import com.prayoglens.slm.ReaderChoice
import com.prayoglens.slm.ReaderTier
import com.prayoglens.slm.RulesQuestionEngine
import com.prayoglens.slm.SlmLoadReport
import com.prayoglens.slm.VisionQuestionEngine
import com.prayoglens.slm.CoachLanguage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NcertPipelineTest {
    private object Photo : ScanImage

    private val projectileText = "A ball is thrown with a speed of 30 m/s at an angle of 60° above the horizontal. Find the time of flight, the range and the maximum height."
    private val vlmJson = """{"topic":"PROJECTILE","givens":[{"name":"u","value":30},{"name":"theta","value":60}],"unknowns":["R"],"confidence":0.9,"claimedAnswers":{"R":%s}}"""

    private class Gate(val events: MutableList<String>) : ScanPhaseGate {
        override suspend fun beforeReaderModelLoad() { events += "gate.beforeReaderLoad" }
        override fun afterReaderModelClosed() { events += "gate.afterReaderClosed" }
        override fun animationStarts() { events += "gate.animationStarts" }
    }

    /** Stands in for the LiteRT VLM: same lifecycle, scripted output. */
    private class ScriptedVlm(val events: MutableList<String>, val json: String, val failLoad: Boolean = false) : VisionQuestionEngine {
        override val tier = ReaderTier.VLM
        override var isLoaded = false
        override suspend fun load(): SlmLoadReport { events += "vlm.load"; if (failLoad) throw IllegalStateException("out of memory"); isLoaded = true; return SlmLoadReport(1) }
        override suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?): ExtractionResult {
            events += "vlm.extract(image=${imageBytes != null})"
            val p = VlmJsonParser.parse(json) as VlmParseResult.Ok
            return ExtractionResult(p.spec, tier)
        }
        override fun close() { events += "vlm.close"; isLoaded = false }
    }

    private class Env(val events: MutableList<String> = mutableListOf()) {
        val metrics = ScanMetricsRecorder()
        var readerOpen = false
        fun pipeline(tier: ReaderTier, readers: List<() -> VisionQuestionEngine>) = NcertPipeline(
            choose = { ReaderChoice(tier, null, "test") },
            makeReaders = { readers },
            encodeImage = { byteArrayOf(1, 2, 3) },
            bridge = NcertSolverBridge(telemetry = metrics),
            explainer = NcertExplainer(null),
            releaseExplainerModel = { events += "explainer.release" },
            gate = Gate(events),
            metrics = metrics,
            readerOpen = { readerOpen },
            deviceRamMb = { 7800 },
            rssMb = { 200.0 },
            dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
    }

    @Test
    fun vlmPathKeepsVisionReaderWeightsExplainerAndAnimationApart() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.VLM, listOf({ ScriptedVlm(e.events, vlmJson.format("79.5")) })).run(projectileText, 0.9, Photo)
        assertTrue(r is NcertScanResult.Solved, r.toString())
        assertEquals(
            listOf("gate.beforeReaderLoad", "vlm.load", "vlm.extract(image=true)", "vlm.close", "gate.afterReaderClosed", "explainer.release", "gate.animationStarts"),
            e.events,
        )
        r as NcertScanResult.Solved
        assertEquals(ReaderTier.VLM, r.reader)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, r.explanation.mode)
        assertEquals(emptyList<Any>(), r.solution.disagreements)
        assertEquals(1, e.metrics.metrics.value.solved)
        assertEquals(ReaderTier.VLM, e.metrics.metrics.value.readerTier)
        assertEquals(200.0, e.metrics.metrics.value.animRssMb)
    }

    @Test
    fun aVlmThatDoesTheMathWrongIsOverruledAndLogged() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.VLM, listOf({ ScriptedVlm(e.events, vlmJson.format("200")) })).run(projectileText, 0.9, Photo) as NcertScanResult.Solved
        assertEquals(1, r.solution.disagreements.size)
        assertEquals(200.0, r.solution.disagreements.single().vlmValue)
        assertEquals(79.53, r.solution.answer("R")!!, 0.4) // 30² sin(120°) / 9.8
        assertEquals(1, e.metrics.metrics.value.vlmDisagreements)
        assertTrue(r.explanation.text.contains("My first reading"))
    }

    @Test
    fun lowConfidenceAbstainsWithARetakePromptAndNeverAnimates() = runTest {
        val e = Env()
        val low = """{"topic":"PROJECTILE","givens":[{"name":"u","value":30},{"name":"theta","value":60}],"unknowns":["R"],"confidence":0.3}"""
        val r = e.pipeline(ReaderTier.VLM, listOf({ ScriptedVlm(e.events, low) })).run(projectileText, 0.9, Photo)
        assertTrue(r is NcertScanResult.Abstain)
        assertTrue("retake the photo" in (r as NcertScanResult.Abstain).message)
        assertFalse("gate.animationStarts" in e.events)
        assertEquals(1, e.metrics.metrics.value.abstains)
        assertEquals("gate.afterReaderClosed", e.events.last())
    }

    @Test
    fun aVlmThatCannotLoadFallsBackToTheRuleReaderAndStillCleansUp() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.VLM, listOf({ ScriptedVlm(e.events, vlmJson.format("1"), failLoad = true) }, { RulesQuestionEngine() })).run(projectileText, 0.95, Photo)
        r as NcertScanResult.Solved
        assertEquals(ReaderTier.OCR_RULES, r.reader)
        assertTrue("vlm.close" in e.events && e.events.indexOf("vlm.close") < e.events.indexOf("gate.afterReaderClosed"))
    }

    @Test
    fun theRuleTierNeverTouchesTheModelGate() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.OCR_RULES, listOf({ RulesQuestionEngine() })).run(projectileText, 0.95, null) as NcertScanResult.Solved
        assertEquals(ReaderTier.OCR_RULES, r.reader)
        assertFalse(e.events.any { it.startsWith("gate.beforeReader") || it == "gate.afterReaderClosed" })
        assertTrue("gate.animationStarts" in e.events)
    }

    @Test
    fun aBlurryPhotoLeadsToTheRetakePromptEvenWithoutAnyModel() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.OCR_RULES, listOf({ RulesQuestionEngine() })).run(projectileText, 0.35, null)
        assertTrue(r is NcertScanResult.Abstain, r.toString())
    }

    @Test
    fun theOcrRecognizerMustBeClosedBeforeAnyReaderModelLoads() = runTest {
        val e = Env().also { it.readerOpen = true }
        val p = e.pipeline(ReaderTier.VLM, listOf({ ScriptedVlm(e.events, vlmJson.format("1")) }))
        assertThrows(IllegalStateException::class.java) { kotlinx.coroutines.runBlocking { p.run(projectileText, 0.9, Photo) } }
        assertTrue(e.events.isEmpty(), "nothing may load while the recognizer is open: ${e.events}")
    }

    @Test
    fun textThatIsNotAPhysicsQuestionIsLeftToTheOlderFlow() = runTest {
        val e = Env()
        val r = e.pipeline(ReaderTier.OCR_RULES, listOf({ RulesQuestionEngine() })).run("Write a short essay on the French Revolution.", 0.9, null)
        assertTrue(r is NcertScanResult.NotNcert)
    }

    // ---- through ScanController

    private class FakeReader(private val text: String, private val events: MutableList<String>) : QuestionReader {
        override suspend fun read(image: ScanImage): OcrResult { events += "ocr"; return OcrResult(text, 0.93) }
        override fun close() { events += "ocr-closed" }
    }

    private fun TestScope.controller(env: Env, text: String): ScanController {
        lateinit var c: ScanController
        c = ScanController(
            scope = this,
            readerFactory = { FakeReader(text, env.events) },
            coach = { p -> GuardedCoach(null).coach(p, CoachLanguage.ENGLISH) },
            computeDispatcher = StandardTestDispatcher(testScheduler),
            ncert = env.pipeline(ReaderTier.OCR_RULES, listOf({ RulesQuestionEngine() })).also { env.readerOpen = false },
        )
        return c
    }

    @Test
    fun aProjectilePhotoIsSolvedAnimatedAndOcrClosesFirst() = runTest {
        val e = Env()
        val c = controller(e, projectileText)
        c.open(); c.readPhoto(Photo); advanceUntilIdle()
        val s = c.state.value
        assertEquals(ScanStage.SOLVED, s.stage)
        assertNotNull(s.ncert)
        assertNull(s.solution)
        assertTrue(e.events.indexOf("ocr-closed") < e.events.indexOf("gate.animationStarts"))
        assertEquals(emptyList<String>(), s.ncert!!.scene.validate())
    }

    @Test
    fun aBounceQuestionStillUsesTheLabFlowAndSkipsTheNcertPipeline() = runTest {
        val e = Env()
        val c = controller(e, "A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce.")
        c.open(); c.readPhoto(Photo); advanceUntilIdle()
        assertEquals(ScanStage.SOLVED, c.state.value.stage)
        assertNotNull(c.state.value.solution)
        assertNull(c.state.value.ncert)
        assertFalse("gate.animationStarts" in e.events)
    }

    @Test
    fun aBounceQuestionMissingValuesIsNeverReadAsFreeFall() = runTest {
        val e = Env()
        val c = controller(e, "A ball is dropped from a height of 2 m and bounces back up. Find the height after the third bounce.")
        c.open(); c.readPhoto(Photo); advanceUntilIdle()
        assertNull(c.state.value.ncert)
        assertFalse("gate.animationStarts" in e.events)
    }

    @Test
    fun anUnreadableQuestionFallsBackToTheEditableReviewScreen() = runTest {
        val e = Env()
        val c = controller(e, "Describe the water cycle in your own words please.")
        c.open(); c.readPhoto(Photo); advanceUntilIdle()
        assertEquals(ScanStage.REVIEW, c.state.value.stage)
        assertNull(c.state.value.ncert)
    }

    @Test
    fun backFromAnNcertAnswerReturnsToTheQuestionText() = runTest {
        val e = Env()
        val c = controller(e, projectileText)
        c.open(); c.readPhoto(Photo); advanceUntilIdle()
        c.back()
        val s = c.state.value
        assertEquals(ScanStage.REVIEW, s.stage)
        assertEquals(projectileText, s.text)
        assertNull(s.ncert)
    }
}
