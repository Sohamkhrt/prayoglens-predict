package com.prayoglens.predict.capture

import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.vision.VisionRecorder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live pendulum capture from the camera tracker. Records until the student taps Done or
 * [maxSec] passes. Needs the ID-badge calibration lock (scale, pivot and length).
 */
class LivePendulumCaptureSource(
    private val vision: VisionRecorder,
    private val maxSec: Double = 20.0,
    private val minTrackedFrames: Int = 30,
    private val tickMs: Long = 50,
) : CaptureSource {

    override val experimentType = ExperimentType.DAMPED_PENDULUM
    override val source = CaptureRecording.Source.LIVE
    override val calibration: CalibrationLock? get() = vision.calibration

    private val stop = AtomicBoolean(false)

    override fun finishEarly() = stop.set(true)

    override fun capture(): Flow<CaptureSnapshot> = channelFlow {
        stop.set(false)
        checkNotNull(vision.calibration) { "the badge hasn't been measured yet" }
        vision.startRecording()
        var elapsed = 0.0
        while (!stop.get() && elapsed < maxSec) {
            send(empty(elapsed, vision.recordedCount()))
            delay(tickMs)
            elapsed += tickMs / 1000.0
        }
        val track = vision.stopRecording()
        val tracked = track.samples.count { it.xPx != null && it.yPx != null }
        check(tracked >= minTrackedFrames) { "the camera only followed the badge for $tracked frames" }
        val recording = CaptureRecording(
            experimentType = experimentType,
            source = source,
            durationSec = elapsed,
            samples = track.samples,
            impacts = emptyList(),
            fps = track.fps,
            imageWidthPx = track.imageWidthPx,
            imageHeightPx = track.imageHeightPx,
            pxPerMeter = track.calibration?.pxPerMeter,
            floorYPx = null,
            pivotPx = track.pivotPx,
            lengthM = track.lengthM,
        )
        send(
            CaptureSnapshot(
                elapsedSec = elapsed, durationSec = null, samples = track.samples, impacts = emptyList(),
                imageWidthPx = track.imageWidthPx, imageHeightPx = track.imageHeightPx,
                floorYPx = null, pivotPx = track.pivotPx, recording = recording, liveFrames = track.samples.size,
            ),
        )
    }

    private fun empty(elapsed: Double, frames: Int) = CaptureSnapshot(
        elapsedSec = elapsed, durationSec = null, samples = emptyList(), impacts = emptyList(),
        imageWidthPx = 0, imageHeightPx = 0, floorYPx = null, pivotPx = null, liveFrames = frames,
    )
}
