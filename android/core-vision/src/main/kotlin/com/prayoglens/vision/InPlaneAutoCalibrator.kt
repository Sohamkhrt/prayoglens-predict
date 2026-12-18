package com.prayoglens.vision

import com.prayoglens.contracts.CalibrationLock
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Turns detections of a known-size reference object into a pixel scale for the plane of motion.
 *
 * - BALL: the 40 mm ping-pong ball *is* the moving object, so its own diameter calibrates the plane
 *   it moves in. Lock = median diameter over [stableFrames] consecutive stable detections.
 * - BADGE: the 85.6 × 54 mm ID badge hangs from the pivot. It must be held still for
 *   [lockDurationSec] before release; both sides give a scale estimate, and their agreement
 *   (the measured aspect vs. 85.6 / 54) proves the badge faces the camera squarely, i.e. no
 *   out-of-plane (Z-axis) foreshortening. The pivot tap then gives the pendulum length L.
 *
 * Call [offer] once per analysed frame (with null when nothing was detected).
 */
class InPlaneAutoCalibrator(
    val kind: TargetKind,
    private val stableFrames: Int = 15,
    private val lockDurationSec: Double = 1.0,
    /** Badge centre may wander this far (px) during the static lock. */
    private val maxStaticJitterPx: Double = 3.0,
    /** A detection whose size deviates more than this from the running median breaks the streak. */
    private val sizeTolerance: Double = 0.06,
    /** Measured badge aspect may deviate this much from 85.6 / 54 before we call it tilted. */
    private val maxAspectError: Double = 0.04,
    private val minScore: Float = 0.3f,
) {
    sealed interface Progress {
        /** [fraction] 0..1 for a progress ring; [hint] is a short, shame-free instruction. */
        data class Collecting(val fraction: Float, val hint: String) : Progress
        data class Locked(val lock: CalibrationLock, val pendulum: PendulumGeometry?) : Progress
    }

    /** Pendulum geometry recovered at lock time (image pixels, +y down). */
    data class PendulumGeometry(
        val pivotX: Double,
        val pivotY: Double,
        val badgeCenterX: Double,
        val badgeCenterY: Double,
        val lengthM: Double,
    )

    private class Sample(val t: Double, val x: Double, val y: Double, val major: Double, val minor: Double)

    private val window = ArrayDeque<Sample>()
    private var pivot: Pair<Double, Double>? = null
    private var locked: Progress.Locked? = null

    val isLocked: Boolean get() = locked != null

    /** Pendulum only: the pivot (where the lanyard is held), usually from a tap on the preview. */
    fun setPivot(x: Double, y: Double) {
        pivot = x to y
    }

    fun reset() {
        window.clear()
        locked = null
    }

    fun offer(detection: Detection?, tSec: Double, timestampMs: Long): Progress {
        locked?.let { return it }
        val d = detection?.takeIf { it.kind == kind && it.score >= minScore }
        if (d == null) {
            if (kind == TargetKind.BADGE) window.clear() // the lock must be continuous
            return collecting()
        }
        return when (kind) {
            TargetKind.BALL -> offerBall(d, tSec, timestampMs)
            TargetKind.BADGE -> offerBadge(d, tSec, timestampMs)
        }
    }

    private fun offerBall(d: Detection, t: Double, ts: Long): Progress {
        if (d.aspect > 1.18) return collecting("Hold the ball still, side-on to the camera")
        val size = d.diameterPx
        if (window.size >= 3) {
            val med = median(window.map { (it.major + it.minor) / 2 })
            if (abs(size / med - 1.0) > sizeTolerance) {
                window.clear()
            }
        }
        window.addLast(Sample(t, d.centerX, d.centerY, d.widthPx, d.heightPx))
        while (window.size > stableFrames) window.removeFirst()
        if (window.size < stableFrames) return collecting()

        val diameters = window.map { (it.major + it.minor) / 2 }
        val med = median(diameters)
        val spread = mad(diameters, med) / med
        val pxPerMeter = med / BALL_DIAMETER_M
        val confidence = (1.0 - spread / 0.04).coerceIn(0.0, 1.0)
        return lock(pxPerMeter, confidence, BALL_DIAMETER_M * 1000, ts, null)
    }

    private fun offerBadge(d: Detection, t: Double, ts: Long): Progress {
        // Per-frame tilt check (twice the lock tolerance, since one frame is noisier than a median).
        if (abs(d.aspect / BADGE_ASPECT - 1.0) > 2 * maxAspectError) {
            window.clear()
            return collecting(TILT_HINT)
        }
        if (window.isNotEmpty()) {
            val cx = median(window.map { it.x })
            val cy = median(window.map { it.y })
            if (hypot(d.centerX - cx, d.centerY - cy) > maxStaticJitterPx) {
                window.clear()
                window.addLast(Sample(t, d.centerX, d.centerY, d.longSidePx, d.shortSidePx))
                return collecting("Hold the badge still for one second")
            }
        }
        window.addLast(Sample(t, d.centerX, d.centerY, d.longSidePx, d.shortSidePx))
        val span = window.last().t - window.first().t
        if (span < lockDurationSec || window.size < stableFrames) return collecting()

        val longPx = median(window.map { it.major })
        val shortPx = median(window.map { it.minor })
        val aspectErr = (longPx / shortPx) / BADGE_ASPECT - 1.0
        if (abs(aspectErr) > maxAspectError) {
            // One side is foreshortened: the badge is turned away from the camera.
            window.clear()
            return collecting(TILT_HINT)
        }
        val pv = pivot ?: return Progress.Collecting(1f, "Tap the point the lanyard hangs from")
        // Both sides measure the same plane; average the two scale estimates.
        val pxPerMeter = 0.5 * (longPx / BADGE_LONG_M + shortPx / BADGE_SHORT_M)
        val cx = median(window.map { it.x })
        val cy = median(window.map { it.y })
        val lengthM = hypot(cx - pv.first, cy - pv.second) / pxPerMeter
        val confidence = (1.0 - abs(aspectErr) / maxAspectError).coerceIn(0.0, 1.0)
        return lock(pxPerMeter, confidence, BADGE_LONG_M * 1000, ts, PendulumGeometry(pv.first, pv.second, cx, cy, lengthM))
    }

    private fun lock(pxPerMeter: Double, confidence: Double, refMm: Double, ts: Long, pend: PendulumGeometry?): Progress {
        val result = Progress.Locked(CalibrationLock(pxPerMeter, confidence.toFloat(), refMm, ts), pend)
        locked = result
        return result
    }

    private fun collecting(hint: String? = null): Progress {
        val frac = when (kind) {
            TargetKind.BALL -> window.size.toFloat() / stableFrames
            TargetKind.BADGE -> if (window.isEmpty()) 0f else ((window.last().t - window.first().t) / lockDurationSec).toFloat()
        }.coerceIn(0f, 1f)
        val text = hint ?: when (kind) {
            TargetKind.BALL -> "Hold the ball where you will drop it"
            TargetKind.BADGE -> "Hold the badge still for one second"
        }
        return Progress.Collecting(frac, text)
    }

    companion object {
        const val BALL_DIAMETER_M = 0.040
        const val BADGE_LONG_M = 0.0856
        const val BADGE_SHORT_M = 0.054
        const val BADGE_ASPECT = BADGE_LONG_M / BADGE_SHORT_M
        private const val TILT_HINT = "Turn the badge so it faces the camera flat"

        internal fun median(v: List<Double>): Double {
            require(v.isNotEmpty())
            val s = v.sorted()
            val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else 0.5 * (s[m - 1] + s[m])
        }

        internal fun mad(v: List<Double>, med: Double): Double = median(v.map { abs(it - med) })
    }
}
