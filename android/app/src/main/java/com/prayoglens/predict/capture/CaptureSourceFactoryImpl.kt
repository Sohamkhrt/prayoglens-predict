package com.prayoglens.predict.capture

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.session.CaptureSourceFactory
import kotlinx.coroutines.flow.Flow

/**
 * Demo: fixtures for both experiments. Live: bounce is timed by the microphone; the live
 * pendulum needs the camera tracker from `:core-vision` (Part 4), so it reports unavailable.
 */
class CaptureSourceFactoryImpl(
    private val fixtures: DemoFixtures,
    private val liveImpacts: () -> Flow<AcousticImpactEvent>,
) : CaptureSourceFactory {

    override fun create(type: ExperimentType, demo: Boolean): CaptureSource? = when {
        demo -> DemoReplayCaptureSource(
            fixture = fixtures.trajectory(type),
            audio = if (type == ExperimentType.BALL_BOUNCE) fixtures.bounceAudio() else null,
        )
        type == ExperimentType.BALL_BOUNCE -> LiveAudioBounceCaptureSource(liveImpacts)
        else -> null
    }
}
