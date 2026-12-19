package com.prayoglens.predict.metrics

import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.capture.TimelineAligner
import com.prayoglens.predict.session.SessionUiState
import com.prayoglens.predict.vision.LiveVision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Raw device readings; Android implementation in `AndroidDeviceProbe`, fakes in tests. */
interface DeviceProbe {
    /** `Debug.getNativeHeapAllocatedSize()`. */
    fun nativeHeapBytes(): Long
    /** `Runtime.totalMemory() - freeMemory()`. */
    fun dalvikHeapBytes(): Long
    /** VmRSS of this process in kB, or null if unreadable. */
    fun rssKb(): Long?
    /** Name of the `PowerManager.THERMAL_STATUS_*` level. */
    fun thermalName(): String
    fun hasInternetPermission(): Boolean
    fun airplaneMode(): Boolean
}

/**
 * Turns session, vision and coach state into [HackMetrics].
 *
 * - Every phase transition writes one `PrayogMetrics` line through [log] (always on, cheap).
 * - While the HUD is visible it refreshes every [intervalMs]; hidden, nothing polls.
 * - Vision FPS is measured from the analyzer's frame counter between two refreshes, never guessed.
 */
class HackMetricsMonitor(
    scope: CoroutineScope,
    private val session: StateFlow<SessionUiState>,
    private val vision: StateFlow<LiveVision.Status>,
    private val probe: DeviceProbe,
    private val log: (String) -> Unit,
    private val clockMs: () -> Long,
    private val intervalMs: Long = 500,
    private val scan: StateFlow<ScanMetrics> = MutableStateFlow(ScanMetrics()),
) {
    private val _metrics = MutableStateFlow(HackMetrics())
    val metrics: StateFlow<HackMetrics> = _metrics.asStateFlow()

    private val _hudVisible = MutableStateFlow(false)
    val hudVisible: StateFlow<Boolean> = _hudVisible.asStateFlow()

    private var run = 0
    private var lastFrames = -1
    private var lastFramesAtMs = 0L
    private var fps: Double? = null
    private var reportedSyncMs: Double? = null

    fun setHudVisible(visible: Boolean) {
        _hudVisible.value = visible
    }

    /** The live bounce source reports the camera→microphone offset it applied. */
    fun reportAcousticSync(offsetSec: Double?) {
        reportedSyncMs = offsetSec?.let { it * 1000.0 }
    }

    /** Reads everything once. Public so tests can step it. */
    fun refresh(): HackMetrics {
        val s = session.value
        val v = vision.value
        val now = clockMs()
        if (v.mode == LiveVision.Mode.OFF || v.frames < lastFrames) {
            fps = null
            lastFrames = -1
        } else if (lastFrames >= 0 && now > lastFramesAtMs) {
            fps = (v.frames - lastFrames) * 1000.0 / (now - lastFramesAtMs)
        }
        if (v.mode != LiveVision.Mode.OFF) {
            lastFrames = v.frames
            lastFramesAtMs = now
        }
        val reply = s.coachReply
        val m = HackMetrics(
            phase = MemoryPhase.of(s.phase),
            run = run,
            visionFps = fps,
            delegate = v.delegate?.hudLabel,
            acousticSyncMs = reportedSyncMs ?: derivedSyncMs(s),
            tokensPerSecond = reply?.tokensPerSecond,
            guardrail = GuardrailStatus.of(reply),
            nativeHeapMb = probe.nativeHeapBytes() / MB,
            dalvikHeapMb = probe.dalvikHeapBytes() / MB,
            rssMb = probe.rssKb()?.let { it / 1024.0 },
            thermal = probe.thermalName(),
            offline = OfflineBadge.of(probe.hasInternetPermission(), probe.airplaneMode()),
            scan = scan.value,
        )
        _metrics.value = m
        return m
    }

    /** Demo replays have no live clock skew: measure the same offset on the recording. */
    private fun derivedSyncMs(s: SessionUiState): Double? {
        val rec = s.capture?.recording ?: return null
        if (rec.impacts.isEmpty()) return null
        return TimelineAligner.offsetSec(rec.samples, rec.impacts.map { it.timestampSec })?.let { it * 1000.0 }
    }

    /**
     * Called by the controller for every transition. Quick back-to-back transitions would be
     * conflated in a StateFlow, so the log must not be driven from it.
     */
    fun onPhase(phase: SessionPhase) {
        if (phase == SessionPhase.CALIBRATING) {
            // Entered from IDLE (new session) or COACHING (Retest): either way a new run starts.
            run++
            reportedSyncMs = null
        }
        log(MetricsFormat.logLine("phase_${phase.name}", refresh(), clockMs()))
    }

    init {
        scope.launch {
            _hudVisible.collectLatest { visible ->
                while (visible) {
                    refresh()
                    delay(intervalMs)
                }
            }
        }
    }

    private companion object {
        const val MB = 1024.0 * 1024.0
    }
}
