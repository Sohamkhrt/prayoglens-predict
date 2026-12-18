package com.prayoglens.predict.capture

import com.prayoglens.contracts.TrajectorySample
import kotlin.math.abs

/**
 * Puts the camera track on the microphone's timeline.
 *
 * Camera and microphone start within a few tens of milliseconds of each other, but the bounce
 * solver cuts the track into flights at the acoustic impact times with only ~25 ms of margin, so
 * that start skew matters. The ball's lowest points in the track are the bounces the microphone
 * heard; the median gap between each low point and its nearest click is the clock offset.
 */
object TimelineAligner {

    /** Times (s) where the ball is at a local lowest point near the floor (image +y is down). */
    fun floorTouchTimes(samples: List<TrajectorySample>, minSeparationSec: Double = 0.1): List<Double> {
        val v = samples.filter { it.yPx != null && it.yPx!!.isFinite() }
        if (v.size < 5) return emptyList()
        val lowest = v.maxOf { it.yPx!! }
        val highest = v.minOf { it.yPx!! }
        val band = 0.06 * (lowest - highest)
        val touches = ArrayList<Double>()
        for (i in 2 until v.size - 2) {
            val y = v[i].yPx!!
            if (y < lowest - band) continue
            val isPeak = (-2..2).all { k -> k == 0 || v[i + k].yPx!! <= y }
            if (!isPeak) continue
            if (touches.isNotEmpty() && v[i].tSec - touches.last() < minSeparationSec) continue
            touches += v[i].tSec
        }
        return touches
    }

    /**
     * Seconds to add to camera times so they match [impactTimesSec], or null when fewer than two
     * bounces pair up within [maxShiftSec] (then the tracks are left as recorded).
     */
    fun offsetSec(samples: List<TrajectorySample>, impactTimesSec: List<Double>, maxShiftSec: Double = 0.25): Double? {
        if (impactTimesSec.isEmpty()) return null
        val diffs = floorTouchTimes(samples).mapNotNull { touch ->
            val nearest = impactTimesSec.minBy { abs(it - touch) }
            (nearest - touch).takeIf { abs(it) <= maxShiftSec }
        }
        if (diffs.size < 2) return null
        val s = diffs.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else 0.5 * (s[m - 1] + s[m])
    }

    fun shift(samples: List<TrajectorySample>, offsetSec: Double): List<TrajectorySample> =
        samples.map { it.copy(tSec = it.tSec + offsetSec) }
}
