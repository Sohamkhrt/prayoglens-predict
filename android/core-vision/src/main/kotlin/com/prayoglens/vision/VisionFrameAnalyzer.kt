package com.prayoglens.vision

import android.graphics.ImageFormat
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/** Receives each analysed camera frame on the analyzer thread. */
fun interface VisionFrameSink {
    /**
     * @param frame packed I420 copy of the camera buffer, in sensor orientation; reused between calls.
     * @param rotationDegrees clockwise rotation that makes the frame upright (CameraX `rotationDegrees`).
     * @param timestampNs sensor timestamp of the frame.
     */
    fun onFrame(frame: YuvFrame, rotationDegrees: Int, timestampNs: Long)
}

/**
 * CameraX `ImageAnalysis.Analyzer` that copies YUV_420_888 frames into a reusable [YuvFrame] and
 * hands them to a [VisionFrameSink] (normally the session's tracker owner).
 * Use with `STRATEGY_KEEP_ONLY_LATEST` so a slow frame drops the next one instead of queueing.
 *
 * After [closeAndRelease] every incoming frame is closed immediately and nothing more is allocated.
 */
class VisionFrameAnalyzer(private val sink: VisionFrameSink) : ImageAnalysis.Analyzer {
    @Volatile private var released = false
    private var frame: YuvFrame? = null

    override fun analyze(image: ImageProxy) {
        image.use { img ->
            if (released || img.format != ImageFormat.YUV_420_888) return
            val planes = img.planes
            val f = YuvFrames.fromPlanes(
                img.width, img.height,
                planes[0].buffer, planes[0].rowStride,
                planes[1].buffer, planes[2].buffer,
                planes[1].rowStride, planes[1].pixelStride,
                reuse = frame,
            )
            frame = f
            sink.onFrame(f, img.imageInfo.rotationDegrees, img.imageInfo.timestamp)
        }
    }

    /** Stops analysis and drops the reusable frame. Unbind the use case first. */
    fun closeAndRelease() {
        released = true
        frame = null
    }
}
