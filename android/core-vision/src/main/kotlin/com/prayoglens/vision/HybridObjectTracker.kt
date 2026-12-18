package com.prayoglens.vision

import kotlin.math.sqrt

/**
 * Per-frame object tracker for one capture session.
 *
 * - Primary: the INT8 neural detector on whichever delegate [DelegateSelector] picked.
 * - Fallback: [CvBlobDetector] runs whenever the neural detector is absent, throws, or returns no
 *   detection above [minNeuralScore]. A runtime failure closes the neural detector for good, so the
 *   tracker degrades to `CV_FALLBACK` instead of retrying a broken delegate every frame.
 * - Resilience: every measurement goes through [KalmanTracker2D], which bridges up to
 *   [KalmanTracker2D.maxBridgedFrames] blurred or dropped frames.
 *
 * Not thread-safe: call from the single CameraX analyzer thread.
 */
class HybridObjectTracker(
    val kind: TargetKind,
    neural: NeuralDetector?,
    private val kalman: KalmanTracker2D = if (kind == TargetKind.BALL) KalmanTracker2D.forBall() else KalmanTracker2D.forPendulum(),
    private val cv: CvBlobDetector = CvBlobDetector(),
    private val minNeuralScore: Float = 0.45f,
    /** Search radius around the prediction once a track exists. */
    private val searchRadiusPx: Double = 160.0,
) : AutoCloseable {
    private var neural: NeuralDetector? = neural?.takeIf { it.isOpen }
    private var released = false

    var neuralFrames = 0; private set
    var cvFrames = 0; private set
    var bridgedFrames = 0; private set
    var lostFrames = 0; private set

    /** Backend currently producing detections, for the HUD. */
    val activeDelegate: ActiveDelegate get() = neural?.delegate ?: ActiveDelegate.CV_FALLBACK

    /** Bytes held by the tracker's model and scratch buffers. 0 after [closeAndRelease]. */
    val retainedBytes: Long get() = (neural?.retainedBytes ?: 0L) + cv.retainedBytes

    val isReleased: Boolean get() = released

    fun process(frame: YuvFrame, tSec: Double): TrackedFrame {
        check(!released) { "Tracker was released; build a new one for the next session" }
        val prediction = kalman.peek(tSec)

        var source = TrackSource.LOST
        var detection: Detection? = null

        neural?.let { nd ->
            val found = try {
                nd.detect(frame, kind, minNeuralScore)
            } catch (ignored: Exception) {
                // A delegate that fails mid-session is not retried: drop to the CV path for good.
                nd.close()
                neural = null
                emptyList()
            }
            detection = pickNearest(found, prediction)
            if (detection != null) source = TrackSource.NEURAL
        }
        if (detection == null) {
            detection = if (prediction != null) {
                cv.detect(frame, kind, prediction.first, prediction.second, searchRadiusPx)
                    ?: cv.detect(frame, kind)
            } else {
                cv.detect(frame, kind)
            }
            if (detection != null) source = TrackSource.CV_FALLBACK
        }

        val d = detection
        val est = kalman.step(tSec, d?.centerX, d?.centerY)
        when {
            d != null && source == TrackSource.NEURAL -> neuralFrames++
            d != null -> cvFrames++
        }
        if (d == null) {
            source = if (est != null && est.status == KalmanTracker2D.Status.BRIDGED) TrackSource.BRIDGED else TrackSource.LOST
            if (source == TrackSource.BRIDGED) bridgedFrames++ else lostFrames++
        }
        val hasPos = est != null && est.status != KalmanTracker2D.Status.LOST
        return TrackedFrame(
            tSec = tSec,
            xPx = if (hasPos) est!!.x else null,
            yPx = if (hasPos) est!!.y else null,
            source = source,
            detection = d,
            delegate = activeDelegate,
        )
    }

    /**
     * Explicit Phase A → Phase B teardown: closes the LiteRT interpreter and its delegate (NPU/GPU
     * buffers), drops the reusable input tensor and every CV scratch buffer, and resets the filter.
     * Must run before `SlmEngine.load()`. Idempotent.
     */
    fun closeAndRelease() {
        if (released) return
        neural?.close()
        neural = null
        cv.release()
        kalman.reset()
        released = true
    }

    override fun close() = closeAndRelease()

    private fun pickNearest(found: List<Detection>, prediction: Pair<Double, Double>?): Detection? {
        if (found.isEmpty()) return null
        if (prediction == null) return found.first()
        return found.minByOrNull { d ->
            val dx = d.centerX - prediction.first
            val dy = d.centerY - prediction.second
            sqrt(dx * dx + dy * dy) - d.score * searchRadiusPx
        }
    }
}
