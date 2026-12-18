package com.prayoglens.vision

import com.prayoglens.vision.DelegateSelector.Attempt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DelegateSelectorTest {
    private val opened = mutableListOf<ActiveDelegate>()

    private fun ok(d: ActiveDelegate) = Attempt(d) {
        opened += d
        ScriptedRunner(d) { FloatArray(24) }
    }

    private fun failing(d: ActiveDelegate, error: Throwable) = Attempt(d) {
        opened += d
        throw error
    }

    @Test
    fun takesTheNpuWhenItWorksAndNeverOpensTheOthers() {
        val sel = DelegateSelector(listOf(ok(ActiveDelegate.NPU), ok(ActiveDelegate.GPU), ok(ActiveDelegate.CPU_XNNPACK))).select()
        assertEquals(ActiveDelegate.NPU, sel.active)
        assertEquals("NPU", sel.hudLine)
        assertEquals(listOf(ActiveDelegate.NPU), opened)
    }

    @Test
    fun cascadesNpuToGpuToXnnpackRecordingWhy() {
        val sel = DelegateSelector(
            listOf(
                failing(ActiveDelegate.NPU, UnsatisfiedLinkError("libQnnHtp.so not found")),
                failing(ActiveDelegate.GPU, IllegalArgumentException("GPU not on allowlist")),
                ok(ActiveDelegate.CPU_XNNPACK),
            ),
        ).select()
        assertEquals(ActiveDelegate.CPU_XNNPACK, sel.active)
        assertEquals("CPU_XNNPACK", sel.active.hudLabel)
        assertEquals(listOf(ActiveDelegate.NPU, ActiveDelegate.GPU), sel.failures.map { it.delegate })
        assertTrue(sel.hudLine.startsWith("CPU_XNNPACK (NPU: libQnnHtp.so not found; GPU: GPU not on allowlist)"), sel.hudLine)
    }

    @Test
    fun everyBackendFailingMeansCvFallbackNotADeadlock() {
        val sel = DelegateSelector(
            listOf(
                failing(ActiveDelegate.NPU, UnsupportedOperationException("no HTP runtime")),
                failing(ActiveDelegate.GPU, RuntimeException("OpenCL init failed")),
                failing(ActiveDelegate.CPU_XNNPACK, IllegalStateException("model has unsupported op")),
            ),
        ).select()
        assertNull(sel.runner)
        assertEquals(ActiveDelegate.CV_FALLBACK, sel.active)
        assertEquals(3, sel.failures.size)
        // The tracker built from this selection still runs.
        val tracker = HybridObjectTracker(TargetKind.BALL, sel.runner?.let { NeuralDetector(it) })
        assertEquals("CV_FALLBACK", tracker.activeDelegate.hudLabel)
    }

    @Test
    fun aRunnerReportingTheWrongBackendIsClosedAndSkipped() {
        val liar = ScriptedRunner(ActiveDelegate.CPU_XNNPACK) { FloatArray(24) }
        val sel = DelegateSelector(listOf(Attempt(ActiveDelegate.GPU) { liar }, ok(ActiveDelegate.CPU_XNNPACK))).select()
        assertEquals(1, liar.closeCount)
        assertEquals(ActiveDelegate.CPU_XNNPACK, sel.active)
        assertEquals("runner reported CPU_XNNPACK", sel.failures.single().reason)
    }

    @Test
    fun yuvConverterWritesRgbInEachInputQuantization() {
        val frame = FrameCanvas(64, 48, FrameCanvas.ORANGE).toYuv()
        val f32 = ByteBuffer.allocateDirect(YuvTensorConverter.bytesFor(8, 8, TensorType.FLOAT32)).order(ByteOrder.nativeOrder())
        YuvTensorConverter.write(frame, f32, 8, 8, TensorType.FLOAT32, Quantization(0f, 0))
        // BT.601 round trip of (255, 140, 0) lands within a few levels.
        assertEquals(1.0f, f32.getFloat(0), 0.02f)
        assertEquals(140 / 255f, f32.getFloat(4), 0.02f)
        assertEquals(0f, f32.getFloat(8), 0.02f)

        val i8 = ByteBuffer.allocateDirect(YuvTensorConverter.bytesFor(8, 8, TensorType.INT8))
        YuvTensorConverter.write(frame, i8, 8, 8, TensorType.INT8, Quantization(1f / 255f, -128))
        assertTrue(i8.get(0).toInt() >= 122, "R = ${i8.get(0)}")
        assertTrue(abs(i8.get(1).toInt() - (140 - 128)) <= 4, "G = ${i8.get(1)}")
        assertTrue(i8.get(2).toInt() <= -124, "B = ${i8.get(2)}")
        assertEquals(8 * 8 * 3, i8.capacity())
    }

    private fun abs(v: Int) = kotlin.math.abs(v)

    @Test
    fun decoderMapsNormalizedRowsBackToFramePixelsAndFiltersByClassAndScore() {
        val out = floatArrayOf(
            0.5f, 0.25f, 0.05f, 0.028125f, 0.92f, 0f, // ball at (360, 320) in a 720×1280 frame, 36 px
            0.5f, 0.6f, 0.107f, 0.038f, 0.88f, 1f, // badge
            0.1f, 0.1f, 0.05f, 0.03f, 0.10f, 0f, // weak ball
        )
        val balls = DetectionDecoder.decode(out, 720, 1280, 0.3f, TargetKind.BALL)
        val b = balls.single()
        assertEquals(360.0, b.centerX, 1e-3)
        assertEquals(320.0, b.centerY, 1e-3)
        assertEquals(36.0, b.widthPx, 1e-3)
        assertEquals(36.0, b.heightPx, 1e-2)
        val badge = DetectionDecoder.decode(out, 720, 1280, 0.3f, TargetKind.BADGE).single()
        assertEquals(77.04, badge.longSidePx, 1e-2)
        assertEquals(48.64, badge.shortSidePx, 1e-2)
        assertSame(TargetKind.BADGE, badge.kind)
    }
}
