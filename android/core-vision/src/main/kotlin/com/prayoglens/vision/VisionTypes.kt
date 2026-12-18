package com.prayoglens.vision

/** What the tracker looks for. */
enum class TargetKind {
    /** 40 mm ping-pong ball (orange or white). */
    BALL,
    /** 85.6 × 54 mm ID badge on a lanyard. */
    BADGE,
}

/**
 * Inference backend actually in use, reported verbatim to the HackTracker HUD.
 * [CV_FALLBACK] means no neural model is running (missing asset or every delegate failed).
 */
enum class ActiveDelegate(val hudLabel: String) {
    NPU("NPU"),
    GPU("GPU"),
    CPU_XNNPACK("CPU_XNNPACK"),
    CV_FALLBACK("CV_FALLBACK"),
}

/**
 * One object candidate in image pixels (origin top-left, +y down).
 *
 * Sizes are oriented (rotation-invariant), measured from the blob's second moments:
 * - BALL: [widthPx] = [heightPx] axes of the fitted ellipse (equal for a circle in the image plane).
 * - BADGE: [widthPx] = long side, [heightPx] = short side, [angleDeg] = long-side direction.
 * [score] is 0..1.
 */
data class Detection(
    val centerX: Double,
    val centerY: Double,
    val widthPx: Double,
    val heightPx: Double,
    val score: Float,
    val kind: TargetKind,
    val angleDeg: Double = 0.0,
) {
    /** Equivalent circle diameter for a ball. */
    val diameterPx: Double get() = (widthPx + heightPx) / 2.0
    val longSidePx: Double get() = maxOf(widthPx, heightPx)
    val shortSidePx: Double get() = minOf(widthPx, heightPx)
    val aspect: Double get() = if (shortSidePx > 0) longSidePx / shortSidePx else Double.POSITIVE_INFINITY
}

/** Source of a tracked position, for the HUD and for trust decisions downstream. */
enum class TrackSource { NEURAL, CV_FALLBACK, BRIDGED, LOST }

/** Output of [HybridObjectTracker] for one frame. */
data class TrackedFrame(
    val tSec: Double,
    /** Filtered position; null when the track is lost. */
    val xPx: Double?,
    val yPx: Double?,
    val source: TrackSource,
    /** The raw detection used this frame (null when bridged/lost). */
    val detection: Detection?,
    val delegate: ActiveDelegate,
)

/**
 * A camera frame in planar YUV 4:2:0 (I420): full-resolution luma, chroma subsampled by 2 in each
 * direction. Rows are tightly packed (stride = width). Converted from CameraX `YUV_420_888`
 * by [YuvFrames.fromPlanes].
 */
class YuvFrame(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val u: ByteArray,
    val v: ByteArray,
) {
    val chromaWidth: Int = (width + 1) / 2
    val chromaHeight: Int = (height + 1) / 2

    init {
        require(width > 0 && height > 0)
        require(y.size >= width * height) { "luma plane too small" }
        require(u.size >= chromaWidth * chromaHeight && v.size >= chromaWidth * chromaHeight) { "chroma plane too small" }
    }

    fun lumaAt(x: Int, y: Int): Int = this.y[y * width + x].toInt() and 0xFF
    fun uAt(x: Int, y: Int): Int = u[(y shr 1) * chromaWidth + (x shr 1)].toInt() and 0xFF
    fun vAt(x: Int, y: Int): Int = v[(y shr 1) * chromaWidth + (x shr 1)].toInt() and 0xFF
}

/** Converts strided YUV_420_888 planes (as CameraX delivers them) into a packed [YuvFrame]. */
object YuvFrames {
    fun fromPlanes(
        width: Int,
        height: Int,
        yBuf: java.nio.ByteBuffer, yRowStride: Int,
        uBuf: java.nio.ByteBuffer, vBuf: java.nio.ByteBuffer,
        uvRowStride: Int, uvPixelStride: Int,
        reuse: YuvFrame? = null,
    ): YuvFrame {
        val frame = reuse?.takeIf { it.width == width && it.height == height }
            ?: YuvFrame(width, height, ByteArray(width * height), ByteArray(((width + 1) / 2) * ((height + 1) / 2)), ByteArray(((width + 1) / 2) * ((height + 1) / 2)))
        for (row in 0 until height) {
            yBuf.position(row * yRowStride)
            yBuf.get(frame.y, row * width, width)
        }
        val cw = frame.chromaWidth
        for (row in 0 until frame.chromaHeight) {
            for (col in 0 until cw) {
                val idx = row * uvRowStride + col * uvPixelStride
                frame.u[row * cw + col] = uBuf.get(idx)
                frame.v[row * cw + col] = vBuf.get(idx)
            }
        }
        return frame
    }
}
