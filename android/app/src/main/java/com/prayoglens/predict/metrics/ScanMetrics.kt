package com.prayoglens.predict.metrics

import com.prayoglens.ncert.BridgeTelemetry
import com.prayoglens.ncert.Disagreement
import com.prayoglens.ncert.NcertTopic
import com.prayoglens.slm.ReaderTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/** Scan-a-question counters for the HUD and the `PrayogMetrics` log. Null means "not measured (yet)". */
data class ScanMetrics(
    val readerTier: ReaderTier? = null,
    val readMs: Long? = null,
    val solved: Int = 0,
    /** Times a reader's own numbers differed from the deterministic solver by more than 2%. */
    val vlmDisagreements: Int = 0,
    /** Times the reader's confidence was below 0.5 and the app asked for a retake. */
    val abstains: Int = 0,
    val guardrailRejections: Int = 0,
    val animFrames: Int = 0,
    /** Share of animation frames that missed the display's frame budget, measured by [FramePacingMeter]. */
    val animMissPct: Double? = null,
    val animRssMb: Double? = null,
)

/**
 * Counts how many animation frames arrived later than the display interval allows. Frame times come
 * from `withFrameNanos`, so this is the real pacing the user sees, not a benchmark guess.
 *
 * A frame "misses" when the gap since the previous frame exceeds [missFactor] x the display interval.
 * Gaps over [pauseGapMs] (paused, backgrounded) are ignored, not counted as misses.
 */
class FramePacingMeter(private val refreshHz: Double = 60.0, private val missFactor: Double = 1.5, private val pauseGapMs: Double = 250.0) {
    var frames = 0
        private set
    var missed = 0
        private set
    private var lastNs = -1L

    fun onFrame(frameTimeNanos: Long) {
        if (lastNs >= 0) {
            val gapMs = (frameTimeNanos - lastNs) / 1e6
            if (gapMs < pauseGapMs) {
                frames++
                if (gapMs > missFactor * 1000.0 / refreshHz) missed++
            }
        }
        lastNs = frameTimeNanos
    }

    /** Call when playback pauses so the idle gap is not measured. */
    fun reset() { lastNs = -1L }

    val missPct: Double? get() = if (frames < 10) null else missed * 100.0 / frames
}

/** Collects solver-bridge events and animation pacing; one `PrayogMetrics event=scan_*` line per event. */
class ScanMetricsRecorder(private val log: (String) -> Unit = {}, private val clockMs: () -> Long = System::currentTimeMillis) : BridgeTelemetry {
    private val _metrics = MutableStateFlow(ScanMetrics())
    val metrics: StateFlow<ScanMetrics> = _metrics.asStateFlow()

    override fun onAbstain(confidence: Double, source: String) {
        _metrics.update { it.copy(abstains = it.abstains + 1) }
        log(line("scan_abstain", "confidence=${"%.2f".format(Locale.US, confidence)} source=$source"))
    }

    override fun onVlmDisagreement(topic: NcertTopic, disagreements: List<Disagreement>) {
        _metrics.update { it.copy(vlmDisagreements = it.vlmDisagreements + 1) }
        val d = disagreements.joinToString(",") { "${it.key}:${"%.4g".format(Locale.US, it.vlmValue)}->${"%.4g".format(Locale.US, it.solverValue)}" }
        log(line("scan_vlm_disagreement", "topic=${topic.name} diffs=$d recomputed=true"))
    }

    override fun onSolved(topic: NcertTopic, checkPassed: Boolean) {
        _metrics.update { it.copy(solved = it.solved + 1) }
        log(line("scan_solved", "topic=${topic.name} check=$checkPassed"))
    }

    fun onRead(tier: ReaderTier, readMs: Long) {
        _metrics.update { it.copy(readerTier = tier, readMs = readMs) }
        log(line("scan_read", "tier=${tier.name} read_ms=$readMs"))
    }

    fun onGuardrailRejection(count: Int) {
        _metrics.update { it.copy(guardrailRejections = it.guardrailRejections + count) }
        log(line("scan_guardrail_reject", "count=$count"))
    }

    fun onAnimationStart(rssMb: Double?) {
        _metrics.update { it.copy(animRssMb = rssMb, animFrames = 0, animMissPct = null) }
        log(line("scan_animation_start", "rss_mb=${rssMb?.let { "%.1f".format(Locale.US, it) } ?: "na"}"))
    }

    fun onAnimationPacing(meter: FramePacingMeter) {
        _metrics.update { it.copy(animFrames = meter.frames, animMissPct = meter.missPct) }
        log(line("scan_animation_pacing", "frames=${meter.frames} miss_pct=${meter.missPct?.let { "%.1f".format(Locale.US, it) } ?: "na"}"))
    }

    private fun line(event: String, rest: String) = "event=$event t_ms=${clockMs()} $rest"
}
