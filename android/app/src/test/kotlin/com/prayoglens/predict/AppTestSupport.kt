package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.capture.CaptureSource
import com.prayoglens.predict.capture.DemoFixtures
import com.prayoglens.predict.capture.DemoReplayCaptureSource
import com.prayoglens.predict.session.CaptureSourceFactory
import java.io.File

object AppTestSupport {
    private val dir = File(requireNotNull(System.getProperty("prayog.fixtures")))

    val fixtures = DemoFixtures { name -> File(dir, name).inputStream() }

    fun demoSource(type: ExperimentType): DemoReplayCaptureSource = DemoReplayCaptureSource(
        fixture = fixtures.trajectory(type),
        audio = if (type == ExperimentType.BALL_BOUNCE) fixtures.bounceAudio() else null,
    )

    /** Demo sources from the fixtures; live sources from [live] (null = unavailable). */
    fun factory(live: (ExperimentType) -> CaptureSource? = { null }) = CaptureSourceFactory { type, demo ->
        if (demo) demoSource(type) else live(type)
    }
}
