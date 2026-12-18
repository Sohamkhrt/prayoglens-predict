package com.prayoglens.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Model-free detector that keeps the lab working when no neural delegate is available
 * (missing `.tflite`, unsupported device, or low neural confidence).
 *
 * Pipeline per frame:
 * 1. Colour mask on a coarse grid (every [gridStep] px): orange or white for the ping-pong ball,
 *    bright neutral white for the ID badge. Frame differencing against the previous luma frame
 *    adds a motion cue that boosts moving blobs over static clutter.
 * 2. Connected components (4-neighbour flood fill on the grid).
 * 3. Shape test from second moments, which is rotation-invariant:
 *    - ball: the two principal axes must agree (aspect ≤ [maxBallAspect]), the blob must fill its
 *      fitted circle, and a radial ring check must find mask inside and background outside
 *      (a cheap circle-Hough-style verification around the candidate centre);
 *    - badge: principal-axis ratio near 85.6 / 54 ≈ 1.585 and the blob must fill its fitted rectangle.
 * 4. The winning blob is re-measured at full resolution inside its bounding box for sub-grid accuracy.
 *
 * All scratch buffers are reused between frames and dropped by [release].
 */
class CvBlobDetector(
    private val gridStep: Int = 2,
    private val minDiameterPx: Double = 8.0,
    private val maxBallAspect: Double = 1.3,
    private val motionLumaDelta: Int = 18,
) {
    private var mask: ByteArray? = null
    private var labels: IntArray? = null
    private var queue: IntArray? = null
    private var prevLuma: ByteArray? = null
    private var prevW = 0
    private var prevH = 0

    /** Bytes currently held in scratch buffers (for memory accounting and leak tests). */
    val retainedBytes: Long
        get() = (mask?.size?.toLong() ?: 0L) + 4L * (labels?.size ?: 0) + 4L * (queue?.size ?: 0) +
            (prevLuma?.size?.toLong() ?: 0L)

    /**
     * Returns the best candidate of [kind], or null. [hintX]/[hintY]/[hintRadiusPx] restrict the
     * search to a window around the tracker's prediction when given.
     */
    fun detect(
        frame: YuvFrame,
        kind: TargetKind,
        hintX: Double? = null,
        hintY: Double? = null,
        hintRadiusPx: Double? = null,
    ): Detection? {
        val w = frame.width
        val h = frame.height
        val gw = (w + gridStep - 1) / gridStep
        val gh = (h + gridStep - 1) / gridStep
        val n = gw * gh
        val m = mask?.takeIf { it.size >= n } ?: ByteArray(n).also { mask = it }
        val lab = labels?.takeIf { it.size >= n } ?: IntArray(n).also { labels = it }
        val q = queue?.takeIf { it.size >= n } ?: IntArray(n).also { queue = it }
        val prev = prevLuma?.takeIf { prevW == w && prevH == h }

        // Search window (grid coordinates).
        var gx0 = 0; var gy0 = 0; var gx1 = gw - 1; var gy1 = gh - 1
        if (hintX != null && hintY != null && hintRadiusPx != null) {
            gx0 = ((hintX - hintRadiusPx) / gridStep).toInt().coerceIn(0, gw - 1)
            gx1 = ((hintX + hintRadiusPx) / gridStep).toInt().coerceIn(0, gw - 1)
            gy0 = ((hintY - hintRadiusPx) / gridStep).toInt().coerceIn(0, gh - 1)
            gy1 = ((hintY + hintRadiusPx) / gridStep).toInt().coerceIn(0, gh - 1)
        }

        // 1. Mask: bit0 = colour match, bit1 = motion.
        for (gy in gy0..gy1) {
            val py = gy * gridStep
            for (gx in gx0..gx1) {
                val px = gx * gridStep
                val i = gy * gw + gx
                lab[i] = 0
                val yv = frame.lumaAt(px, py)
                val colour = matches(kind, yv, frame.uAt(px, py), frame.vAt(px, py))
                var bits = if (colour) 1 else 0
                if (colour && prev != null) {
                    val d = abs(yv - (prev[py * w + px].toInt() and 0xFF))
                    if (d > motionLumaDelta) bits = bits or 2
                }
                m[i] = bits.toByte()
            }
        }
        rememberLuma(frame)

        // 2 + 3. Components → coarse shape test → full-resolution re-measure (+ ring check).
        var best: Detection? = null
        var label = 0
        for (gy in gy0..gy1) for (gx in gx0..gx1) {
            val start = gy * gw + gx
            if (m[start].toInt() and 1 == 0 || lab[start] != 0) continue
            label++
            val c = flood(start, label, m, lab, q, gw, gx0, gy0, gx1, gy1) ?: continue
            if (c.count * gridStep * gridStep < PI * minDiameterPx * minDiameterPx / 4) continue
            val coarse = scoreGrid(c, kind) ?: continue
            var d = refine(frame, kind, coarse) ?: continue
            if (hintX != null && hintY != null && hintRadiusPx != null) {
                // Prefer the blob nearest the prediction.
                val dx = d.centerX - hintX
                val dy = d.centerY - hintY
                val dist = sqrt(dx * dx + dy * dy) / max(hintRadiusPx, 1.0)
                d = d.copy(score = d.score * (1.0 - 0.4 * min(dist, 1.0)).toFloat())
            }
            if (best == null || d.score > best.score) best = d
        }
        return best
    }

    /** Forgets the previous frame (motion cue), e.g. after a camera rebind. */
    fun resetMotion() {
        prevW = 0; prevH = 0
    }

    /** Drops every scratch buffer. The detector stays usable and re-allocates lazily. */
    fun release() {
        mask = null; labels = null; queue = null; prevLuma = null
        prevW = 0; prevH = 0
    }

    private fun rememberLuma(frame: YuvFrame) {
        val n = frame.width * frame.height
        val buf = prevLuma?.takeIf { it.size == n } ?: ByteArray(n).also { prevLuma = it }
        System.arraycopy(frame.y, 0, buf, 0, n)
        prevW = frame.width; prevH = frame.height
    }

    private class Moments {
        var count = 0
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        var motion = 0
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1

        fun add(x: Double, y: Double) {
            count++
            sx += x; sy += y; sxx += x * x; syy += y * y; sxy += x * y
        }
    }

    /** A blob that passed the coarse shape test: its score and its grid bounding box (px). */
    private class Candidate(
        val score: Float,
        val boxX0: Int, val boxY0: Int, val boxX1: Int, val boxY1: Int,
    )

    private fun flood(
        start: Int, label: Int, m: ByteArray, lab: IntArray, q: IntArray, gw: Int,
        gx0: Int, gy0: Int, gx1: Int, gy1: Int,
    ): Moments? {
        val mom = Moments()
        var head = 0
        var tail = 0
        q[tail++] = start
        lab[start] = label
        while (head < tail) {
            val i = q[head++]
            val gx = i % gw
            val gy = i / gw
            mom.add(gx.toDouble(), gy.toDouble())
            if (m[i].toInt() and 2 != 0) mom.motion++
            if (gx < mom.minX) mom.minX = gx
            if (gx > mom.maxX) mom.maxX = gx
            if (gy < mom.minY) mom.minY = gy
            if (gy > mom.maxY) mom.maxY = gy
            if (gx > gx0) tail = push(i - 1, label, m, lab, q, tail)
            if (gx < gx1) tail = push(i + 1, label, m, lab, q, tail)
            if (gy > gy0) tail = push(i - gw, label, m, lab, q, tail)
            if (gy < gy1) tail = push(i + gw, label, m, lab, q, tail)
        }
        return if (mom.count >= 3) mom else null
    }

    private fun push(j: Int, label: Int, m: ByteArray, lab: IntArray, q: IntArray, tail: Int): Int {
        if (m[j].toInt() and 1 == 0 || lab[j] != 0) return tail
        lab[j] = label
        q[tail] = j
        return tail + 1
    }

    /** Principal axes from moments. Returns (major, minor, angle) in the units of the samples. */
    private fun axes(mom: Moments, step: Double): Triple<Double, Double, Double> {
        val n = mom.count.toDouble()
        val mx = mom.sx / n
        val my = mom.sy / n
        // Variance of a uniformly filled pixel cell adds step²/12 per axis; the sample variance of
        // cell centres under-reports a shape's continuous variance by exactly that amount.
        val vxx = (mom.sxx / n - mx * mx) + 1.0 / 12.0
        val vyy = (mom.syy / n - my * my) + 1.0 / 12.0
        val vxy = mom.sxy / n - mx * my
        val tr = vxx + vyy
        val det = vxx * vyy - vxy * vxy
        val disc = sqrt(max(0.0, tr * tr / 4 - det))
        val l1 = tr / 2 + disc
        val l2 = max(1e-9, tr / 2 - disc)
        val angle = 0.5 * atan2(2 * vxy, vxx - vyy)
        return Triple(sqrt(l1) * step, sqrt(l2) * step, angle)
    }

    private fun scoreGrid(mom: Moments, kind: TargetKind): Candidate? {
        val step = gridStep.toDouble()
        val n = mom.count.toDouble()
        val (s1, s2, _) = axes(mom, step)
        var score = shapeScore(kind, s1, s2, n * step * step) ?: return null
        score *= (0.7 + 0.3 * mom.motion / n)
        return Candidate(
            score.toFloat(),
            mom.minX * gridStep, mom.minY * gridStep, mom.maxX * gridStep, mom.maxY * gridStep,
        )
    }

    /**
     * From axis standard deviations to object sizes:
     * a filled disc of diameter d has σ = d/4 on every axis; a filled rectangle of side L has σ = L/√12.
     */
    private fun sizes(kind: TargetKind, s1: Double, s2: Double): Pair<Double, Double> = when (kind) {
        TargetKind.BALL -> 4.0 * s1 to 4.0 * s2
        TargetKind.BADGE -> sqrt(12.0) * s1 to sqrt(12.0) * s2
    }

    private fun shapeScore(kind: TargetKind, s1: Double, s2: Double, area: Double): Double? {
        val ratio = s1 / s2
        return when (kind) {
            TargetKind.BALL -> {
                if (ratio > maxBallAspect) return null
                val d = 2.0 * (s1 + s2) // mean of 4σ
                val fill = area / (PI * d * d / 4)
                if (fill < 0.75 || fill > 1.25) return null
                (1.0 - (ratio - 1.0) / (maxBallAspect - 1.0) * 0.5) * (1.0 - min(1.0, abs(fill - 1.0) * 2))
            }
            TargetKind.BADGE -> {
                val target = BADGE_ASPECT
                if (ratio < target * 0.75 || ratio > target * 1.3) return null
                val l = sqrt(12.0) * s1
                val wd = sqrt(12.0) * s2
                val fill = area / (l * wd)
                if (fill < 0.8 || fill > 1.2) return null
                (1.0 - abs(ratio / target - 1.0)) * (1.0 - min(1.0, abs(fill - 1.0) * 2))
            }
        }.coerceIn(0.0, 1.0)
    }

    /**
     * Radial ring check at full resolution: 16 rays from the centre; at 0.6 r the colour must
     * match, at 1.15 r it must not. A square with the same second moments fails on its four
     * diagonals (its corners reach 1.22 r), so this rejects boxes, phones and other orange clutter.
     * Returns the fraction of rays that agree (1.0 = a clean circle).
     */
    private fun ringCheck(frame: YuvFrame, kind: TargetKind, cx: Double, cy: Double, r: Double): Double {
        var ok = 0
        for (k in 0 until 16) {
            val a = 2 * PI * k / 16
            val c = cos(a)
            val s = sin(a)
            val inside = colourAt(frame, kind, cx + 0.6 * r * c, cy + 0.6 * r * s) == true
            val outside = colourAt(frame, kind, cx + 1.15 * r * c, cy + 1.15 * r * s) != true
            if (inside && outside) ok++
        }
        return ok / 16.0
    }

    /** Colour test at a continuous position (pixel x covers [x, x+1)); null outside the frame. */
    private fun colourAt(frame: YuvFrame, kind: TargetKind, x: Double, y: Double): Boolean? {
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        if (ix !in 0 until frame.width || iy !in 0 until frame.height) return null
        return matches(kind, frame.lumaAt(ix, iy), frame.uAt(ix, iy), frame.vAt(ix, iy))
    }

    /**
     * Re-measures the candidate at full resolution from the colour-matching pixels inside its box
     * (pixel centres at +0.5), re-checks its shape, and for a ball runs the ring check.
     */
    private fun refine(frame: YuvFrame, kind: TargetKind, c: Candidate): Detection? {
        val margin = 2 * gridStep
        val x0 = max(0, c.boxX0 - margin)
        val y0 = max(0, c.boxY0 - margin)
        val x1 = min(frame.width - 1, c.boxX1 + margin)
        val y1 = min(frame.height - 1, c.boxY1 + margin)
        val mom = Moments()
        for (y in y0..y1) for (x in x0..x1) {
            if (matches(kind, frame.lumaAt(x, y), frame.uAt(x, y), frame.vAt(x, y))) mom.add(x + 0.5, y + 0.5)
        }
        if (mom.count < 8) return null
        val n = mom.count.toDouble()
        val cx = mom.sx / n
        val cy = mom.sy / n
        val (s1, s2, angle) = axes(mom, 1.0)
        if (shapeScore(kind, s1, s2, n) == null) return null
        // Coarse score already carries the shape fit and the motion cue.
        var score = c.score.toDouble()
        if (kind == TargetKind.BALL) {
            // Circle radius from the mean axis: r = 2σ for a filled disc.
            val ring = ringCheck(frame, kind, cx, cy, s1 + s2)
            if (ring < MIN_RING_AGREEMENT) return null
            score *= ring
        }
        val (major, minor) = sizes(kind, s1, s2)
        return Detection(cx, cy, major, minor, score.toFloat(), kind, Math.toDegrees(angle))
    }

    companion object {
        const val BADGE_ASPECT = 85.6 / 54.0
        private const val MIN_RING_AGREEMENT = 14.0 / 16.0

        /** Colour classes in BT.601 YUV (full range, chroma centred on 128). */
        fun matches(kind: TargetKind, y: Int, u: Int, v: Int): Boolean = when (kind) {
            TargetKind.BALL -> isOrange(y, u, v) || isWhite(y, u, v, 200)
            TargetKind.BADGE -> isWhite(y, u, v, 185)
        }

        private fun isOrange(y: Int, u: Int, v: Int) = v > 160 && u < 110 && y > 60
        private fun isWhite(y: Int, u: Int, v: Int, minY: Int) = y >= minY && abs(u - 128) < 22 && abs(v - 128) < 22
    }
}
