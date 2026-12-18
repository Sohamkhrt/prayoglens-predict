package com.prayoglens.vision

import android.graphics.ImageFormat
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy

/**
 * CameraX `ImageAnalysis.Analyzer` that feeds YUV_420_888 frames to a [HybridObjectTracker].
 * Use with `STRATEGY_KEEP_ONLY_LATEST` so a slow frame drops the next one instead of queueing.
 *
 * The packed [YuvFrame] is reused across frames. After [closeAndRelease] every incoming frame is
 * closed immediately and nothing more is allocated.
 */
class VisionFrameAnalyzer(
    private val tracker: HybridObjectTracker,
    private val onFrame: (TrackedFrame, YuvFrame) -> Unit,
) : ImageAnalysis.Analyzer {
    @Volatile private var released = false
    private var frame: YuvFrame? = null
    private var firstTimestampNs = -1L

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
            val ts = img.imageInfo.timestamp
            if (firstTimestampNs < 0) firstTimestampNs = ts
            val tSec = (ts - firstTimestampNs) / 1e9
            onFrame(tracker.process(f, tSec), f)
        }
    }

    /** Stops analysis and releases the tracker plus the reusable frame. Unbind the use case first. */
    fun closeAndRelease() {
        released = true
        tracker.closeAndRelease()
        frame = null
    }
}
