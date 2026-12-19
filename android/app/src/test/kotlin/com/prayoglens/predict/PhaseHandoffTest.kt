package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.handoff.PhaseHandoffCoordinator
import com.prayoglens.predict.handoff.PhaseHandoffCoordinator.Step
import com.prayoglens.predict.handoff.ProcessMemory
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachMode
import com.prayoglens.slm.FallbackReason
import com.prayoglens.slm.GuardedCoach
import com.prayoglens.slm.SlmEngine
import com.prayoglens.slm.SlmGeneration
import com.prayoglens.slm.SlmLoadReport
import com.prayoglens.slm.SlmPrompt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/** Records every lifecycle call into [events], shared with the camera/tracker lambdas. */
private class OrderedEngine(private val events: MutableList<String>, private val answer: String) : SlmEngine {
    override val kind = CoachMode.ON_DEVICE_MODEL
    private var loaded = false
    override val isLoaded get() = loaded
    override suspend fun load(): SlmLoadReport { events += "slm.load"; loaded = true; return SlmLoadReport(900) }
    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration {
        events += "slm.generate"
        return SlmGeneration(answer, 500, 30, 21.0, true)
    }
    override fun resetConversation() { events += "slm.resetKv" }
    override fun close() { events += "slm.unload"; loaded = false }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PhaseHandoffTest {
    private val events = mutableListOf<String>()
    private var rssCalls = 0
    private val goodAnswer = "Nature kept 61% of the height each bounce. What happens to the gaps between bounces?"

    private fun coordinator(model: SlmEngine? = OrderedEngine(events, goodAnswer)) = PhaseHandoffCoordinator(
        unbindCamera = { events += "camera.unbind" },
        closeTracker = { events += "tracker.close" },
        coach = GuardedCoach(model),
        gcHint = { events += "gc" },
        rssKb = { events += "rss"; if (rssCalls++ == 0) 410_000L else 780_000L },
    )

    private fun TestScope.controller(h: PhaseHandoffCoordinator) = SessionController(
        scope = this,
        sources = AppTestSupport.factory(),
        visionGate = h,
        computeDispatcher = StandardTestDispatcher(testScheduler),
        coachGateway = h,
    )

    private fun SessionController.runDemoBounce(testScope: TestScope) {
        selectExperiment(ExperimentType.BALL_BOUNCE)
        begin(); confirmCalibration()
        updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        startCapture(); testScope.advanceUntilIdle()
    }

    @Test
    fun visionIsFullyReleasedBeforeTheModelLoads() = runTest {
        val h = coordinator()
        val c = controller(h)
        c.runDemoBounce(this)
        assertEquals(SessionPhase.COACHING, c.state.value.phase)
        assertEquals(
            listOf("camera.unbind", "tracker.close", "gc", "rss", "slm.load", "slm.generate", "rss"),
            events,
            "unbind → close tracker → GC hint → Phase A RSS → load → generate → Phase B RSS",
        )
        assertEquals(410_000L, h.phaseARssKb)
        assertEquals(780_000L, h.phaseBRssKb)
        assertEquals(
            listOf(Step.UNBIND_CAMERA, Step.CLOSE_TRACKER, Step.GC_HINT, Step.PHASE_A_RSS, Step.SLM_GENERATE, Step.PHASE_B_RSS),
            h.log.map { it.step },
        )
        val reply = c.state.value.coachReply!!
        assertEquals(CoachMode.ON_DEVICE_MODEL, reply.mode)
        assertEquals(21.0, reply.tokensPerSecond)
        assertEquals(900L, reply.loadTimeMs)
    }

    @Test
    fun theModelRefusesToRunBeforeVisionIsReleased() = runTest {
        val h = coordinator()
        val payload = TestPayloads.bounce()
        val e = assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { h.coach(payload, CoachLanguage.ENGLISH) }
        }
        assertTrue(e.message!!.contains("Vision must be released"))
        assertTrue(events.none { it.startsWith("slm") }, "model must not be touched: $events")
    }

    @Test
    fun retestReleasesTheKvCacheAndRequiresAFreshVisionRelease() = runTest {
        val h = coordinator()
        val c = controller(h)
        c.runDemoBounce(this)
        events.clear()
        c.retest()
        assertEquals(listOf("slm.resetKv"), events)
        assertEquals(SessionPhase.CALIBRATING, c.state.value.phase)
        assertEquals(false, h.visionReleased)
        assertNull(c.state.value.coachReply)
        c.abort()
        assertEquals(listOf("slm.resetKv", "slm.unload"), events)
    }

    @Test
    fun withoutAModelTheTemplateCoachAnswersAndSaysWhy() = runTest {
        val h = coordinator(model = null)
        val c = controller(h)
        c.runDemoBounce(this)
        val reply = c.state.value.coachReply!!
        assertEquals(CoachMode.GROUNDED_TEMPLATE, reply.mode)
        assertEquals(FallbackReason.MODEL_NOT_INSTALLED, reply.reason)
        assertTrue(reply.badge.contains("model file not installed"))
        assertTrue(events.none { it.startsWith("slm") })
    }

    @Test
    fun aHallucinatingModelNeverReachesTheStudent() = runTest {
        val h = coordinator(OrderedEngine(events, "The ball lost 55% energy loss each bounce."))
        val c = controller(h)
        c.runDemoBounce(this)
        val reply = c.state.value.coachReply!!
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, reply.reason)
        assertTrue(!reply.text.contains("55"))
    }

    @Test
    fun switchingToHindiRecoachesTheSameFacts() = runTest {
        val h = coordinator(model = null)
        val c = controller(h)
        c.runDemoBounce(this)
        assertEquals(CoachLanguage.ENGLISH, c.state.value.coachReply!!.language)
        c.setLanguage(CoachLanguage.HINDI); advanceUntilIdle()
        val reply = c.state.value.coachReply!!
        assertEquals(CoachLanguage.HINDI, reply.language)
        assertTrue(reply.text.any { it in '\u0900'..'\u097F' })
        val pct = c.state.value.payload!!.facts.first { it.key == "energyLossPct" }.display
        assertTrue(reply.text.contains(pct))
        // The choice survives a retest and going home.
        c.retest(); assertEquals(CoachLanguage.HINDI, c.state.value.language)
    }

    @Test
    fun processMemoryReadsVmRssAndIsNullOffDevice() {
        val dir = Files.createTempDirectory("proc").toFile()
        try {
            val status = File(dir, "status")
            status.writeText("Name:\tapp\nVmPeak:\t 2000000 kB\nVmRSS:\t  412345 kB\nThreads:\t12\n")
            assertEquals(412_345L, ProcessMemory.rssKb(status))
            assertNull(ProcessMemory.rssKb(File(dir, "missing")))
        } finally {
            dir.deleteRecursively()
        }
    }
}

class ScanHandoffTest {
    @Test
    fun readerModelLoadReleasesVisionFirstAndTheAnimationStartsWithNothingResident() = kotlinx.coroutines.test.runTest {
        val events = mutableListOf<String>()
        val h = PhaseHandoffCoordinator(
            unbindCamera = { events += "camera.unbind" },
            closeTracker = { events += "tracker.close" },
            coach = GuardedCoach(null),
            gcHint = { events += "gc" },
            rssKb = { 400_000L },
        )
        h.beforeReaderModelLoad()
        assertTrue(h.visionReleased)
        h.afterReaderModelClosed()
        h.animationStarts()
        assertEquals(listOf("camera.unbind", "tracker.close", "gc", "gc"), events)
        val steps = h.log.map { it.step }
        assertEquals(
            listOf(Step.UNBIND_CAMERA, Step.CLOSE_TRACKER, Step.GC_HINT, Step.PHASE_A_RSS, Step.SCAN_READER_LOAD, Step.SCAN_READER_UNLOAD, Step.SCAN_ANIMATION_START),
            steps,
        )
        assertEquals(400_000L, h.log.last().rssKb)
    }

    @Test
    fun vlmLoadDoesNotReleaseVisionTwice() = kotlinx.coroutines.test.runTest {
        var unbinds = 0
        val h = PhaseHandoffCoordinator(unbindCamera = { unbinds++ }, closeTracker = {}, coach = GuardedCoach(null), gcHint = {}, rssKb = { null })
        h.releaseVision()
        h.beforeReaderModelLoad()
        assertEquals(1, unbinds)
    }
}
