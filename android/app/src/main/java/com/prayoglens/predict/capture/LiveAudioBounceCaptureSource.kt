package com.prayoglens.predict.capture

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.TrajectorySample
import com.prayoglens.predict.vision.VisionRecorder
import com.prayoglens.predict.vision.VisionRecording
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live bounce capture. The microphone times every bounce (CLAUDE.md rule 4: audio Δt must work
 * without vision); when [vision] is present and calibrated, the camera track rides along so the
 * solver can also measure g, after [TimelineAligner] puts it on the audio timeline.
 *
 * Ends when the student taps Done, [maxSec] passes, or the ball has gone quiet for [settleSec]
 * after at least [minImpacts] bounces.
 *
 * @param impacts cold flow of impacts, e.g. `LiveAudioCaptureEngine.impacts()`; cancelling it releases the mic.
 */
class LiveAudioBounceCaptureSource(
    private val impacts: () -> Flow<AcousticImpactEvent>,
    private val vision: VisionRecorder? = null,
    private val maxSec: Double = 12.0,
    private val settleSec: Double = 1.2,
    private val minImpacts: Int = 3,
    private val tickMs: Long = 50,
    /** Camera→microphone clock offset (s) applied to the track, or null when no bounces paired up. For the HUD. */
    private val onSyncOffset: (Double?) -> Unit = {},
) : CaptureSource {

    override val experimentType = ExperimentType.BALL_BOUNCE
    override val source = CaptureRecording.Source.LIVE
    override val calibration: CalibrationLock? get() = vision?.calibration

    private val stop = AtomicBoolean(false)

    override fun finishEarly() = stop.set(true)

    override fun capture(): Flow<CaptureSnapshot> = channelFlow {
        stop.set(false)
        val heard = mutableListOf<AcousticImpactEvent>()
        val cam = vision?.takeIf { it.calibration != null }
        cam?.startRecording()
        val listener = launch { impacts().collect { synchronized(heard) { heard += it } } }
        var elapsed = 0.0
        while (true) {
            val snapshotImpacts = synchronized(heard) { heard.toList() }
            val lastImpact = snapshotImpacts.lastOrNull()?.timestampSec
            val settled = snapshotImpacts.size >= minImpacts && lastImpact != null && elapsed - lastImpact >= settleSec
            val done = stop.get() || elapsed >= maxSec || settled
            if (done) {
                listener.cancel()
                val track = cam?.stopRecording()
                send(snapshot(elapsed, snapshotImpacts, cam?.recordedCount() ?: 0, recording(elapsed, snapshotImpacts, track)))
                break
            }
            send(snapshot(elapsed, snapshotImpacts, cam?.recordedCount() ?: 0, null))
            delay(tickMs)
            elapsed += tickMs / 1000.0
        }
    }

    private fun snapshot(elapsed: Double, impacts: List<AcousticImpactEvent>, frames: Int, recording: CaptureRecording?) =
        CaptureSnapshot(
            elapsedSec = elapsed,
            durationSec = null,
            samples = recording?.samples ?: emptyList(),
            impacts = impacts,
            imageWidthPx = recording?.imageWidthPx ?: 0,
            imageHeightPx = recording?.imageHeightPx ?: 0,
            floorYPx = null,
            pivotPx = null,
            recording = recording,
            liveFrames = frames,
        )

    private fun recording(elapsed: Double, impacts: List<AcousticImpactEvent>, track: VisionRecording?): CaptureRecording {
        val offset = track?.samples?.let { TimelineAligner.offsetSec(it, impacts.map { e -> e.timestampSec }) }
        onSyncOffset(offset)
        val samples: List<TrajectorySample> = track?.samples?.let { s -> offset?.let { TimelineAligner.shift(s, it) } ?: s } ?: emptyList()
        return CaptureRecording(
            experimentType = experimentType,
            source = source,
            durationSec = elapsed,
            samples = samples,
            impacts = impacts,
            fps = track?.fps ?: 60.0,
            imageWidthPx = track?.imageWidthPx ?: 0,
            imageHeightPx = track?.imageHeightPx ?: 0,
            pxPerMeter = track?.calibration?.pxPerMeter,
            floorYPx = null,
            pivotPx = null,
        )
    }
}
