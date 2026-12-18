package com.prayoglens.vision

import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.TrajectoryFixture
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object Fixtures {
    private val dir = File(checkNotNull(System.getProperty("prayog.fixtures")) { "prayog.fixtures not set" })

    fun trajectory(name: String): TrajectoryFixture =
        ContractJson.decodeFromString(TrajectoryFixture.serializer(), File(dir, name).readText())

    val bounce: TrajectoryFixture by lazy { trajectory("bounce_pingpong_trajectory.json") }
    val pendulum: TrajectoryFixture by lazy { trajectory("pendulum_large_angle.json") }

    /**
     * Noise-free ball-centre y (px) for the bounce fixture, rebuilt from its ground truth:
     * free fall from the release, then each flight leaves the floor at v₀·eᵏ.
     */
    fun bounceTrueY(t: Double, f: TrajectoryFixture = bounce): Double {
        val gt = f.groundTruth
        val g = gt.g
        val drop = checkNotNull(gt.dropHeightM)
        val release = checkNotNull(gt.releaseTimeSec)
        val impacts = checkNotNull(gt.impactTimesSec)
        val e = checkNotNull(gt.restitutionE)
        val radiusM = f.referenceObjectMm / 2000.0
        val h = when {
            t <= release -> drop
            t < impacts[0] -> max(0.0, drop - 0.5 * g * (t - release) * (t - release))
            else -> {
                val k = impacts.indexOfLast { it <= t } + 1
                val tau = t - impacts[k - 1]
                val v = sqrt(2 * g * drop) * Math.pow(e, k.toDouble())
                max(0.0, v * tau - 0.5 * g * tau * tau)
            }
        }
        return checkNotNull(f.floorYPx) - (h + radiusM) * f.pxPerMeter
    }
}

/**
 * Renders synthetic camera frames: flat RGB background plus anti-aliased discs and rotated
 * rectangles (4 × 4 supersampling), converted to BT.601 full-range I420 exactly like a camera.
 */
class FrameCanvas(val width: Int, val height: Int, private val bg: Rgb = Rgb(70, 74, 80)) {
    data class Rgb(val r: Int, val g: Int, val b: Int)

    private val rr = FloatArray(width * height)
    private val gg = FloatArray(width * height)
    private val bb = FloatArray(width * height)

    init { clear() }

    fun clear() {
        rr.fill(bg.r.toFloat()); gg.fill(bg.g.toFloat()); bb.fill(bg.b.toFloat())
    }

    fun fillRect(x0: Int, y0: Int, x1: Int, y1: Int, c: Rgb) {
        for (y in max(0, y0) until min(height, y1)) for (x in max(0, x0) until min(width, x1)) {
            val i = y * width + x
            rr[i] = c.r.toFloat(); gg[i] = c.g.toFloat(); bb[i] = c.b.toFloat()
        }
    }

    fun disc(cx: Double, cy: Double, radius: Double, c: Rgb) =
        paint(cx - radius - 1, cy - radius - 1, cx + radius + 1, cy + radius + 1, c) { x, y ->
            val dx = x - cx; val dy = y - cy
            dx * dx + dy * dy <= radius * radius
        }

    fun rotatedRect(cx: Double, cy: Double, long: Double, short: Double, angleDeg: Double, c: Rgb) {
        val a = Math.toRadians(angleDeg)
        val ca = cos(a); val sa = sin(a)
        val ext = (long + short) / 2 + 1
        paint(cx - ext, cy - ext, cx + ext, cy + ext, c) { x, y ->
            val dx = x - cx; val dy = y - cy
            val u = dx * ca + dy * sa
            val v = -dx * sa + dy * ca
            kotlin.math.abs(u) <= long / 2 && kotlin.math.abs(v) <= short / 2
        }
    }

    private inline fun paint(x0: Double, y0: Double, x1: Double, y1: Double, c: Rgb, inside: (Double, Double) -> Boolean) {
        val px0 = max(0, x0.toInt()); val py0 = max(0, y0.toInt())
        val px1 = min(width - 1, x1.toInt() + 1); val py1 = min(height - 1, y1.toInt() + 1)
        for (py in py0..py1) for (px in px0..px1) {
            var hits = 0
            for (sy in 0 until 4) for (sx in 0 until 4) {
                if (inside(px + (sx + 0.5) / 4, py + (sy + 0.5) / 4)) hits++
            }
            if (hits == 0) continue
            val a = hits / 16f
            val i = py * width + px
            rr[i] = rr[i] * (1 - a) + c.r * a
            gg[i] = gg[i] * (1 - a) + c.g * a
            bb[i] = bb[i] * (1 - a) + c.b * a
        }
    }

    fun toYuv(reuse: YuvFrame? = null): YuvFrame {
        val cw = (width + 1) / 2
        val ch = (height + 1) / 2
        val f = reuse ?: YuvFrame(width, height, ByteArray(width * height), ByteArray(cw * ch), ByteArray(cw * ch))
        for (i in 0 until width * height) {
            f.y[i] = clamp(0.299 * rr[i] + 0.587 * gg[i] + 0.114 * bb[i]).toByte()
        }
        for (cy in 0 until ch) for (cx in 0 until cw) {
            var u = 0.0; var v = 0.0; var n = 0
            for (dy in 0..1) for (dx in 0..1) {
                val x = 2 * cx + dx; val y = 2 * cy + dy
                if (x >= width || y >= height) continue
                val i = y * width + x
                u += -0.168736 * rr[i] - 0.331264 * gg[i] + 0.5 * bb[i] + 128
                v += 0.5 * rr[i] - 0.418688 * gg[i] - 0.081312 * bb[i] + 128
                n++
            }
            f.u[cy * cw + cx] = clamp(u / n).toByte()
            f.v[cy * cw + cx] = clamp(v / n).toByte()
        }
        return f
    }

    private fun clamp(v: Double) = v.roundToInt().coerceIn(0, 255)

    companion object {
        val ORANGE = Rgb(255, 140, 0)
        val WHITE = Rgb(245, 245, 242)
    }
}

/**
 * Plain-Kotlin [ModelRunner] standing in for a LiteRT backend in unit tests. [respond] produces
 * output 0 for each call, so tests can script detections, low confidence, or a delegate crash.
 */
class ScriptedRunner(
    override val delegate: ActiveDelegate,
    private val rows: Int = 4,
    override val inputType: TensorType = TensorType.INT8,
    private val respond: (call: Int) -> FloatArray,
) : ModelRunner {
    var calls = 0; private set
    var closeCount = 0; private set
    private var buffers: ByteArray? = ByteArray(320 * 320 * 3) // stands in for tensor arenas

    override val inputShape = intArrayOf(1, 320, 320, 3)
    override val inputQuantization = Quantization(1f / 255f, -128)
    override val outputShape = intArrayOf(1, rows, DetectionDecoder.ROW)
    override val retainedBytes: Long get() = buffers?.size?.toLong() ?: 0L

    override fun run(input: ByteBuffer): FloatArray {
        check(buffers != null) { "run after close" }
        require(input.capacity() == 320 * 320 * 3) { "unexpected input size ${input.capacity()}" }
        return respond(calls++)
    }

    override fun close() {
        closeCount++
        buffers = null
    }
}
