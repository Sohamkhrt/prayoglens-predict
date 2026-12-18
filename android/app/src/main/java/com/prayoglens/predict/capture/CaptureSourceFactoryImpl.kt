package com.prayoglens.predict.capture

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.session.CaptureSourceFactory
import com.prayoglens.predict.vision.VisionRecorder
import kotlinx.coroutines.flow.Flow

/**
 * Demo: fixtures for both experiments. Live: bounce is timed by the microphone with the camera
 * track alongside when calibrated; the pendulum is tracked by the camera alone.
 */
class CaptureSourceFactoryImpl(
    private val fixtures: DemoFixtures,
    private val vision: VisionRecorder?,
    private val onSyncOffset: (Double?) -> Unit = {},
    private val liveImpacts: () -> Flow<AcousticImpactEvent>,
) : CaptureSourceFactory {

    override fun create(type: ExperimentType, demo: Boolean): CaptureSource? = when {
        demo -> DemoReplayCaptureSource(
            fixture = fixtures.trajectory(type),
            audio = if (type == ExperimentType.BALL_BOUNCE) fixtures.bounceAudio() else null,
        )
        type == ExperimentType.BALL_BOUNCE -> LiveAudioBounceCaptureSource(liveImpacts, vision, onSyncOffset = onSyncOffset)
        else -> vision?.let { LivePendulumCaptureSource(it) }
    }
}
