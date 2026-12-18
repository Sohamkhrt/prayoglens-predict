package com.prayoglens.predict.camera

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.vision.VisionFrameAnalyzer
import com.prayoglens.vision.VisionFrameSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the CameraX binding for live runs: the preview plus an `ImageAnalysis` use case that feeds
 * YUV_420_888 frames to [frameSink] (the tracker owner) on a dedicated analyzer thread.
 * [releaseVision] grabs the last preview frame (the frozen backdrop for the coaching overlay),
 * unbinds every use case and closes the analyzer, so the camera is closed before REASONING_SLM.
 */
class CameraSession(context: Context, private val frameSink: VisionFrameSink) : VisionGate {

    private val appContext = context.applicationContext
    private var provider: ProcessCameraProvider? = null
    private var previewRef: WeakReference<PreviewView>? = null
    private var analyzer: VisionFrameAnalyzer? = null
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vision-analyzer").apply { isDaemon = true }
    }

    private val _frozenFrame = MutableStateFlow<ImageBitmap?>(null)
    /** Last preview frame captured at release; shown behind the 3-curve overlay. */
    val frozenFrame: StateFlow<ImageBitmap?> = _frozenFrame.asStateFlow()

    private val _bound = MutableStateFlow(false)
    val bound: StateFlow<Boolean> = _bound.asStateFlow()

    /** Binds the back camera's preview to [previewView]. Must run on the main thread. */
    fun bind(owner: LifecycleOwner, previewView: PreviewView) {
        previewRef = WeakReference(previewView)
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            val p = runCatching { future.get() }.getOrElse {
                Log.w(TAG, "Camera provider unavailable", it)
                return@addListener
            }
            provider = p
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            analyzer?.closeAndRelease()
            val frameAnalyzer = VisionFrameAnalyzer(frameSink).also { analyzer = it }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
                .also { it.setAnalyzer(analysisExecutor, frameAnalyzer) }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                _bound.value = true
            }.onFailure { Log.w(TAG, "Camera bind failed", it) }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /** Unbind without freezing a frame (screen left early). */
    fun unbind() {
        provider?.unbindAll()
        analyzer?.closeAndRelease()
        analyzer = null
        _bound.value = false
    }

    override suspend fun releaseVision() = withContext(Dispatchers.Main) {
        if (_bound.value) {
            _frozenFrame.value = previewRef?.get()?.bitmap?.asImageBitmap()
        }
        provider?.unbindAll()
        analyzer?.closeAndRelease()
        analyzer = null
        provider = null
        previewRef = null
        _bound.value = false
    }

    /** Stops the analyzer thread; call when the owning ViewModel is cleared. */
    fun shutdown() {
        unbind()
        analysisExecutor.shutdown()
    }

    fun clearFrozenFrame() {
        _frozenFrame.value = null
    }

    private companion object {
        const val TAG = "CameraSession"
    }
}
