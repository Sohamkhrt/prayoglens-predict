package com.prayoglens.predict.capture

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live bounce capture timed by sound alone (CLAUDE.md rule 4: audio Δt must work without vision).
 * Collects [impacts] until the student taps Stop, [maxSec] passes, or the ball has gone quiet for
 * [settleSec] after at least [minImpacts] bounces.
 *
 * @param impacts cold flow of impacts, e.g. `LiveAudioCaptureEngine.impacts()`; cancelling it releases the mic.
 */
class LiveAudioBounceCaptureSource(
    private val impacts: () -> Flow<AcousticImpactEvent>,
    private val maxSec: Double = 12.0,
    private val settleSec: Double = 1.2,
    private val minImpacts: Int = 3,
    private val tickMs: Long = 50,
) : CaptureSource {

    override val experimentType = ExperimentType.BALL_BOUNCE
    override val source = CaptureRecording.Source.LIVE
    override val calibration: CalibrationLock? = null

    private val stop = AtomicBoolean(false)

    override fun finishEarly() = stop.set(true)

    override fun capture(): Flow<CaptureSnapshot> = channelFlow {
        stop.set(false)
        val heard = mutableListOf<AcousticImpactEvent>()
        val listener = launch { impacts().collect { synchronized(heard) { heard += it } } }
        var elapsed = 0.0
        while (true) {
            val snapshotImpacts = synchronized(heard) { heard.toList() }
            val lastImpact = snapshotImpacts.lastOrNull()?.timestampSec
            val settled = snapshotImpacts.size >= minImpacts && lastImpact != null && elapsed - lastImpact >= settleSec
            val done = stop.get() || elapsed >= maxSec || settled
            if (done) {
                listener.cancel()
                send(snapshot(elapsed, snapshotImpacts, recording(elapsed, snapshotImpacts)))
                break
            }
            send(snapshot(elapsed, snapshotImpacts, null))
            delay(tickMs)
            elapsed += tickMs / 1000.0
        }
    }

    private fun snapshot(elapsed: Double, impacts: List<AcousticImpactEvent>, recording: CaptureRecording?) =
        CaptureSnapshot(
            elapsedSec = elapsed,
            durationSec = null,
            samples = emptyList(),
            impacts = impacts,
            imageWidthPx = 0,
            imageHeightPx = 0,
            floorYPx = null,
            pivotPx = null,
            recording = recording,
        )

    private fun recording(elapsed: Double, impacts: List<AcousticImpactEvent>) = CaptureRecording(
        experimentType = experimentType,
        source = source,
        durationSec = elapsed,
        samples = emptyList(),
        impacts = impacts,
        fps = 60.0,
        imageWidthPx = 0,
        imageHeightPx = 0,
        pxPerMeter = null,
        floorYPx = null,
        pivotPx = null,
    )
}
