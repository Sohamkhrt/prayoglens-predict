package com.prayoglens.predict

import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.metrics.DeviceProbe
import com.prayoglens.predict.metrics.GuardrailStatus
import com.prayoglens.predict.metrics.HackMetrics
import com.prayoglens.predict.metrics.HackMetricsMonitor
import com.prayoglens.predict.metrics.MemoryPhase
import com.prayoglens.predict.metrics.MetricsFormat
import com.prayoglens.predict.metrics.OfflineBadge
import com.prayoglens.predict.session.SessionUiState
import com.prayoglens.predict.ui.hudDescription
import com.prayoglens.predict.ui.hudRows
import com.prayoglens.predict.vision.LiveVision
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachMode
import com.prayoglens.slm.CoachReply
import com.prayoglens.slm.FallbackReason
import com.prayoglens.vision.ActiveDelegate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private class FakeProbe : DeviceProbe {
    var native = 40L * 1024 * 1024
    var dalvik = 12L * 1024 * 1024
    var rss: Long? = 410_000
    var thermal = "NONE"
    var internet = false
    var airplane = true
    override fun nativeHeapBytes() = native
    override fun dalvikHeapBytes() = dalvik
    override fun rssKb() = rss
    override fun thermalName() = thermal
    override fun hasInternetPermission() = internet
    override fun airplaneMode() = airplane
}

private fun reply(mode: CoachMode, reason: FallbackReason, tps: Double? = null) =
    CoachReply("t", mode, reason, CoachLanguage.ENGLISH, 5, null, tps)

@OptIn(ExperimentalCoroutinesApi::class)
class HackMetricsTest {

    @Test
    fun phasesMapToTheTwoMemoryPhases() {
        val a = listOf(SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION)
        val b = listOf(SessionPhase.REASONING_SLM, SessionPhase.COACHING)
        assertTrue(a.all { MemoryPhase.of(it) == MemoryPhase.A_VISION })
        assertTrue(b.all { MemoryPhase.of(it) == MemoryPhase.B_SLM })
        assertEquals(MemoryPhase.IDLE, MemoryPhase.of(SessionPhase.IDLE))
        assertEquals("Phase A: Vision", MemoryPhase.A_VISION.label)
        assertEquals("Phase B: SLM", MemoryPhase.B_SLM.label)
    }

    @Test
    fun verifiedIsEarnedOnlyByAModelReplyThatPassedTheCheck() {
        assertEquals(GuardrailStatus.VERIFIED, GuardrailStatus.of(reply(CoachMode.ON_DEVICE_MODEL, FallbackReason.NONE, 20.0)))
        assertEquals(GuardrailStatus.CAUGHT, GuardrailStatus.of(reply(CoachMode.GROUNDED_TEMPLATE, FallbackReason.NUMBER_CHECK_FAILED)))
        assertEquals(GuardrailStatus.TEMPLATE, GuardrailStatus.of(reply(CoachMode.GROUNDED_TEMPLATE, FallbackReason.MODEL_NOT_INSTALLED)))
        assertEquals(GuardrailStatus.NONE, GuardrailStatus.of(null))
    }

    @Test
    fun offlineBadgeNeedsNoInternetPermissionNotJustAirplaneMode() {
        assertEquals(OfflineBadge.OFFLINE_100, OfflineBadge.of(hasInternetPermission = false, airplane = false))
        assertEquals(OfflineBadge.AIRPLANE_ONLY, OfflineBadge.of(hasInternetPermission = true, airplane = true))
        assertEquals(OfflineBadge.NETWORK_POSSIBLE, OfflineBadge.of(hasInternetPermission = true, airplane = false))
        assertEquals("OFFLINE 100%", OfflineBadge.OFFLINE_100.label)
    }

    @Test
    fun logLineIsOneParsableKeyValueLine() {
        val m = HackMetrics(
            phase = MemoryPhase.B_SLM, run = 3, visionFps = 29.96, delegate = "CV_FALLBACK", acousticSyncMs = -12.34,
            tokensPerSecond = 21.04, guardrail = GuardrailStatus.VERIFIED, nativeHeapMb = 40.0, dalvikHeapMb = 12.5,
            rssMb = 400.4, thermal = "LIGHT", offline = OfflineBadge.OFFLINE_100,
        )
        val line = MetricsFormat.logLine("phase_COACHING", m, 1234)
        assertEquals(
            "event=phase_COACHING run=3 phase=B t_ms=1234 fps=30.0 delegate=CV_FALLBACK acoustic_dt_ms=-12.3 tok_s=21.0 " +
                "guardrail=VERIFIED native_mb=40.0 dalvik_mb=12.5 rss_mb=400.4 thermal=LIGHT offline=OFFLINE_100",
            line,
        )
        val kv = line.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(14, kv.size)
        assertTrue(line.lines().size == 1)
        val empty = MetricsFormat.logLine("x", HackMetrics(), 0)
        assertTrue("fps=na" in empty && "delegate=na" in empty && "tok_s=na" in empty && "rss_mb=na" in empty)
    }

    @Test
    fun hudRowsCoverEveryRequiredMetricAndSpeakThemToo() {
        val m = HackMetrics(phase = MemoryPhase.A_VISION, run = 2, visionFps = 59.8, delegate = "GPU", thermal = "MODERATE", offline = OfflineBadge.OFFLINE_100, rssMb = 300.0)
        val keys = hudRows(m).map { it.first }
        assertEquals(
            listOf("Phase", "Vision", "Acoustic Δt sync", "SLM decode", "Guardrail", "Heap native / dalvik", "Process RSS", "Thermal", "Network"),
            keys,
        )
        val text = hudRows(m).joinToString { it.second }
        assertTrue("Phase A: Vision" in text && "59.8 fps" in text && "GPU" in text && "MODERATE" in text && "OFFLINE 100%" in text)
        assertTrue(hudDescription(m).startsWith("Profiling HUD."))
    }

    @Test
    fun monitorLogsEveryPhaseTransitionAndCountsRuns() = runTest {
        val session = MutableStateFlow(SessionUiState())
        val vision = MutableStateFlow(LiveVision.Status())
        val lines = mutableListOf<String>()
        val monitor = HackMetricsMonitor(backgroundScope, session, vision, FakeProbe(), lines::add, { currentTime })
        runCurrent()
        monitor.onPhase(SessionPhase.IDLE)
        val seq = listOf(
            SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION,
            SessionPhase.REASONING_SLM, SessionPhase.COACHING, SessionPhase.CALIBRATING, SessionPhase.IDLE,
        )
        for (p in seq) {
            session.value = session.value.copy(phase = p)
            monitor.onPhase(p)
            runCurrent()
        }
        val events = lines.map { it.substringAfter("event=").substringBefore(' ') }
        assertEquals(
            listOf("phase_IDLE") + seq.map { "phase_${it.name}" },
            events,
        )
        val runs = lines.map { Regex("run=(\\d+)").find(it)!!.groupValues[1].toInt() }
        assertEquals(listOf(0, 1, 1, 1, 1, 1, 1, 2, 2), runs)
        assertTrue(lines[5].contains("phase=B"), lines[5])
        assertTrue(lines[1].contains("phase=A"))
        assertTrue(lines[0].contains("offline=OFFLINE_100"))
        assertEquals(MemoryPhase.IDLE, monitor.metrics.value.phase)
    }

    @Test
    fun monitorMeasuresFpsFromFrameCountsAndShowsDelegateAndReadings() = runTest {
        val session = MutableStateFlow(SessionUiState(phase = SessionPhase.CAPTURING))
        val vision = MutableStateFlow(LiveVision.Status(mode = LiveVision.Mode.TRACKING, frames = 0, delegate = ActiveDelegate.NPU))
        val probe = FakeProbe()
        val monitor = HackMetricsMonitor(backgroundScope, session, vision, probe, {}, { currentTime }, intervalMs = 500)
        runCurrent()
        assertNull(monitor.metrics.value.visionFps)
        monitor.setHudVisible(true)
        runCurrent()
        vision.value = vision.value.copy(frames = 15)
        advanceTimeBy(500); runCurrent()
        assertEquals(30.0, monitor.metrics.value.visionFps!!, 0.5)
        assertEquals("NPU", monitor.metrics.value.delegate)
        assertEquals(40.0, monitor.metrics.value.nativeHeapMb, 0.01)
        assertEquals(12.0, monitor.metrics.value.dalvikHeapMb, 0.01)
        assertEquals(410_000 / 1024.0, monitor.metrics.value.rssMb!!, 0.01)
        probe.thermal = "MODERATE"
        vision.value = vision.value.copy(frames = 45)
        advanceTimeBy(500); runCurrent()
        assertEquals(60.0, monitor.metrics.value.visionFps!!, 0.5)
        assertEquals("MODERATE", monitor.metrics.value.thermal)
        // Vision released: fps reading is dropped rather than left stale.
        vision.value = LiveVision.Status()
        advanceTimeBy(500); runCurrent()
        assertNull(monitor.metrics.value.visionFps)
    }

    @Test
    fun hiddenHudDoesNotPoll() = runTest {
        val probe = object : DeviceProbe by FakeProbe() {
            var reads = 0
            override fun nativeHeapBytes(): Long { reads++; return 1 }
        }
        val monitor = HackMetricsMonitor(backgroundScope, MutableStateFlow(SessionUiState()), MutableStateFlow(LiveVision.Status()), probe, {}, { currentTime })
        runCurrent()
        val afterInit = probe.reads
        advanceTimeBy(5_000); runCurrent()
        assertEquals(afterInit, probe.reads, "no polling while hidden")
        monitor.setHudVisible(true)
        advanceTimeBy(2_000); runCurrent()
        assertTrue(probe.reads > afterInit + 3)
        monitor.setHudVisible(false)
        runCurrent()
        val shown = probe.reads
        advanceTimeBy(5_000); runCurrent()
        assertEquals(shown, probe.reads)
    }

    @Test
    fun coachReplyFeedsDecodeSpeedAndGuardrailRows() = runTest {
        val session = MutableStateFlow(SessionUiState(phase = SessionPhase.COACHING, coachReply = reply(CoachMode.ON_DEVICE_MODEL, FallbackReason.NONE, 18.5)))
        val monitor = HackMetricsMonitor(backgroundScope, session, MutableStateFlow(LiveVision.Status()), FakeProbe(), {}, { currentTime })
        runCurrent()
        val m = monitor.refresh()
        assertEquals(18.5, m.tokensPerSecond)
        assertEquals(GuardrailStatus.VERIFIED, m.guardrail)
        assertNotNull(m.rssMb)
    }

    @Test
    fun acousticSyncIsReportedOrDerivedFromADemoRecording() = runTest {
        val session = MutableStateFlow(SessionUiState())
        val monitor = HackMetricsMonitor(backgroundScope, session, MutableStateFlow(LiveVision.Status()), FakeProbe(), {}, { currentTime })
        runCurrent()
        assertNull(monitor.refresh().acousticSyncMs)
        monitor.reportAcousticSync(0.0123)
        assertEquals(12.3, monitor.refresh().acousticSyncMs!!, 0.01)
        monitor.reportAcousticSync(null)
        assertNull(monitor.refresh().acousticSyncMs)
    }
}
