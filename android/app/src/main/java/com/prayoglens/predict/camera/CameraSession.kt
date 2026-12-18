package com.prayoglens.predict.camera

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.prayoglens.predict.capture.VisionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Owns the CameraX binding for live runs. [releaseVision] grabs the last preview frame (the
 * frozen backdrop for the coaching overlay) and then unbinds every use case, so the camera is
 * closed before REASONING_SLM begins.
 */
class CameraSession(context: Context) : VisionGate {

    private val appContext = context.applicationContext
    private var provider: ProcessCameraProvider? = null
    private var previewRef: WeakReference<PreviewView>? = null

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
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                _bound.value = true
            }.onFailure { Log.w(TAG, "Camera bind failed", it) }
        }, ContextCompat.getMainExecutor(appContext))
    }

    /** Unbind without freezing a frame (screen left early). */
    fun unbind() {
        provider?.unbindAll()
        _bound.value = false
    }

    override suspend fun releaseVision() = withContext(Dispatchers.Main) {
        if (_bound.value) {
            _frozenFrame.value = previewRef?.get()?.bitmap?.asImageBitmap()
        }
        provider?.unbindAll()
        provider = null
        previewRef = null
        _bound.value = false
    }

    fun clearFrozenFrame() {
        _frozenFrame.value = null
    }

    private companion object {
        const val TAG = "CameraSession"
    }
}
