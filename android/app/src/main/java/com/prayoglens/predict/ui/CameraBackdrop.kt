package com.prayoglens.predict.ui

import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prayoglens.predict.camera.CameraSession

/** Full-screen live camera feed behind the session screens (live mode only). */
@Composable
fun CameraBackdrop(camera: CameraSession, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView-backed so the last frame can be frozen as the coaching backdrop.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    DisposableEffect(owner, previewView) {
        camera.bind(owner, previewView)
        onDispose { camera.unbind() }
    }
    AndroidView(
        factory = { previewView },
        modifier = modifier.semantics { contentDescription = "Live camera view of your experiment" },
    )
}
