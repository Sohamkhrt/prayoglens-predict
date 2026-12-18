package com.prayoglens.vision

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Element type of a model's input tensor. */
enum class TensorType { UINT8, INT8, FLOAT32 }

/** Affine quantization of a tensor: real = scale · (q − zeroPoint). scale = 0 means not quantized. */
data class Quantization(val scale: Float, val zeroPoint: Int)

/**
 * One loaded model on one inference backend. Implemented by [LiteRtModelRunner] on device and by
 * plain-Kotlin runners in unit tests.
 */
interface ModelRunner : AutoCloseable {
    val delegate: ActiveDelegate
    /** NHWC input shape, e.g. [1, 320, 320, 3]. */
    val inputShape: IntArray
    val inputType: TensorType
    val inputQuantization: Quantization

    /** Runs one inference on [input] (rewound, native order) and returns output 0 dequantized, flattened. */
    fun run(input: ByteBuffer): FloatArray

    /** Shape of output 0, e.g. [1, N, 6]. */
    val outputShape: IntArray

    /** Bytes of native/direct memory this runner holds (tensors, delegate buffers, model mapping). */
    val retainedBytes: Long
}

/**
 * Writes a YUV frame into a model input tensor: nearest-neighbour stretch to the input size
 * (320 × 320 for the bundled detector) and BT.601 YUV → RGB, then the input's own quantization.
 */
object YuvTensorConverter {
    fun write(frame: YuvFrame, dst: ByteBuffer, inW: Int, inH: Int, type: TensorType, q: Quantization) {
        dst.rewind()
        val sx = frame.width.toDouble() / inW
        val sy = frame.height.toDouble() / inH
        for (ty in 0 until inH) {
            val y = ((ty + 0.5) * sy).toInt().coerceIn(0, frame.height - 1)
            for (tx in 0 until inW) {
                val x = ((tx + 0.5) * sx).toInt().coerceIn(0, frame.width - 1)
                val yy = frame.lumaAt(x, y)
                val u = frame.uAt(x, y) - 128
                val v = frame.vAt(x, y) - 128
                putChannel(dst, clamp(yy + 1.402 * v), type, q)
                putChannel(dst, clamp(yy - 0.344136 * u - 0.714136 * v), type, q)
                putChannel(dst, clamp(yy + 1.772 * u), type, q)
            }
        }
        dst.rewind()
    }

    fun bytesFor(inW: Int, inH: Int, type: TensorType): Int =
        inW * inH * 3 * if (type == TensorType.FLOAT32) 4 else 1

    private fun clamp(v: Double): Int = v.roundToInt().coerceIn(0, 255)

    private fun putChannel(dst: ByteBuffer, c: Int, type: TensorType, q: Quantization) {
        when (type) {
            TensorType.FLOAT32 -> dst.putFloat(c / 255f)
            TensorType.UINT8 -> dst.put(quantize(c, q, 0, 255).toByte())
            TensorType.INT8 -> dst.put(quantize(c, q, -128, 127).toByte())
        }
    }

    /** Models trained on 0..1 inputs carry scale ≈ 1/255; unquantized byte inputs take raw 0..255. */
    private fun quantize(c: Int, q: Quantization, lo: Int, hi: Int): Int {
        if (q.scale <= 0f) return (if (lo < 0) c - 128 else c).coerceIn(lo, hi)
        return ((c / 255f) / q.scale + q.zeroPoint).roundToInt().coerceIn(lo, hi)
    }
}

/**
 * Output contract of `assets/models/ball_badge_int8.tflite` (see docs/CONTRACTS.md):
 * output 0 is `[1, N, 6]` rows of (cx, cy, w, h, score, classId) with box values normalized to
 * the 0..1 input frame, after NMS. Class 0 = ball, 1 = badge.
 */
object DetectionDecoder {
    const val ROW = 6

    fun decode(
        out: FloatArray,
        frameW: Int,
        frameH: Int,
        minScore: Float,
        want: TargetKind,
    ): List<Detection> {
        val result = ArrayList<Detection>()
        var i = 0
        while (i + ROW <= out.size) {
            val score = out[i + 4]
            val cls = out[i + 5].roundToInt()
            val kind = when (cls) { 0 -> TargetKind.BALL; 1 -> TargetKind.BADGE; else -> null }
            if (kind == want && score >= minScore && out[i + 2] > 0f && out[i + 3] > 0f) {
                val w = out[i + 2].toDouble() * frameW
                val h = out[i + 3].toDouble() * frameH
                result += Detection(
                    centerX = out[i].toDouble() * frameW,
                    centerY = out[i + 1].toDouble() * frameH,
                    widthPx = maxOf(w, h).takeIf { kind == TargetKind.BADGE } ?: w,
                    heightPx = minOf(w, h).takeIf { kind == TargetKind.BADGE } ?: h,
                    score = score,
                    kind = kind,
                    angleDeg = if (kind == TargetKind.BADGE && h > w) 90.0 else 0.0,
                )
            }
            i += ROW
        }
        return result.sortedByDescending { it.score }
    }
}

/**
 * Neural detector: owns the [ModelRunner] and its reusable input buffer.
 */
class NeuralDetector(private var runner: ModelRunner?) : AutoCloseable {
    private var input: ByteBuffer? = null

    val delegate: ActiveDelegate get() = runner?.delegate ?: ActiveDelegate.CV_FALLBACK
    val isOpen: Boolean get() = runner != null

    val retainedBytes: Long
        get() = (runner?.retainedBytes ?: 0L) + (input?.capacity()?.toLong() ?: 0L)

    fun detect(frame: YuvFrame, kind: TargetKind, minScore: Float): List<Detection> {
        val r = checkNotNull(runner) { "Neural detector already released" }
        val inH = r.inputShape[1]
        val inW = r.inputShape[2]
        val need = YuvTensorConverter.bytesFor(inW, inH, r.inputType)
        val buf = input?.takeIf { it.capacity() == need }
            ?: ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder()).also { input = it }
        YuvTensorConverter.write(frame, buf, inW, inH, r.inputType, r.inputQuantization)
        val out = r.run(buf)
        return DetectionDecoder.decode(out, frame.width, frame.height, minScore, kind)
    }

    /** Closes the interpreter + delegate and drops the input buffer. Idempotent. */
    override fun close() {
        runner?.close()
        runner = null
        input = null
    }
}
