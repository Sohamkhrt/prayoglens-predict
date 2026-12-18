package com.prayoglens.predict.capture

import com.prayoglens.audio.AcousticBounceDetector
import com.prayoglens.audio.PcmAudio
import com.prayoglens.audio.WavReader
import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.TrajectoryFixture
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Opens a bundled fixture by file name (Android assets in the app, the fixtures dir in tests). */
fun interface FixtureOpener {
    fun open(name: String): InputStream
}

/** The golden fixtures used by Demo Replay Mode. */
class DemoFixtures(private val opener: FixtureOpener) {

    fun trajectory(type: ExperimentType): TrajectoryFixture {
        val name = when (type) {
            ExperimentType.BALL_BOUNCE -> BOUNCE_TRAJECTORY
            ExperimentType.DAMPED_PENDULUM -> PENDULUM_TRAJECTORY
        }
        val text = opener.open(name).use { it.readBytes().toString(Charsets.UTF_8) }
        return ContractJson.decodeFromString(TrajectoryFixture.serializer(), text)
    }

    fun bounceAudio(): PcmAudio = opener.open(BOUNCE_AUDIO).use { WavReader.read(it.readBytes()) }

    companion object {
        const val BOUNCE_TRAJECTORY = "bounce_pingpong_trajectory.json"
        const val BOUNCE_AUDIO = "bounce_pingpong_tile.wav"
        const val PENDULUM_TRAJECTORY = "pendulum_large_angle.json"
    }
}

/**
 * Demo Replay Mode: streams a recorded fixture through the same pipeline as a live run. The
 * trajectory is revealed in real time and the bounce WAV is pushed through the real
 * [AcousticBounceDetector] chunk by chunk, so impacts appear exactly when they are heard.
 *
 * Time advances by [tickMs] per frame using `delay`, so tests run on virtual time.
 */
class DemoReplayCaptureSource(
    private val fixture: TrajectoryFixture,
    private val audio: PcmAudio?,
    private val tickMs: Long = 33,
    private val speed: Double = 1.0,
) : CaptureSource {

    init {
        require(tickMs > 0 && speed > 0)
    }

    override val experimentType: ExperimentType = fixture.experimentType
    override val source = CaptureRecording.Source.DEMO_REPLAY

    override val calibration = CalibrationLock(
        pxPerMeter = fixture.pxPerMeter,
        planeConfidence = 1f,
        referenceObjectMm = fixture.referenceObjectMm,
        timestampMs = 0L,
    )

    private val skip = AtomicBoolean(false)

    val durationSec: Double = maxOf(
        fixture.samples.lastOrNull()?.tSec?.plus(1.0 / fixture.fps) ?: 0.0,
        audio?.durationSec ?: 0.0,
    )

    override fun finishEarly() = skip.set(true)

    override fun capture(): Flow<CaptureSnapshot> = flow {
        skip.set(false)
        val detector = audio?.let { AcousticBounceDetector() }
        val impacts = mutableListOf<AcousticImpactEvent>()
        var audioPos = 0
        var elapsed = 0.0
        while (true) {
            val done = skip.get() || elapsed >= durationSec
            if (done) elapsed = durationSec
            if (detector != null && audio != null) {
                val target = minOf(audio.samples.size, (elapsed * audio.sampleRate).toInt())
                if (target > audioPos) {
                    impacts += detector.process(audio.samples, audioPos, target - audioPos)
                    audioPos = target
                }
                if (done) impacts += detector.flush()
            }
            val visible = fixture.samples.filter { it.tSec <= elapsed }
            emit(snapshot(elapsed, visible, impacts.toList(), if (done) recording(impacts.toList()) else null))
            if (done) break
            delay(tickMs)
            elapsed += tickMs / 1000.0 * speed
        }
    }

    private fun snapshot(
        elapsed: Double,
        samples: List<com.prayoglens.contracts.TrajectorySample>,
        impacts: List<AcousticImpactEvent>,
        recording: CaptureRecording?,
    ) = CaptureSnapshot(
        elapsedSec = elapsed,
        durationSec = durationSec,
        samples = samples,
        impacts = impacts,
        imageWidthPx = fixture.imageWidthPx,
        imageHeightPx = fixture.imageHeightPx,
        floorYPx = fixture.floorYPx,
        pivotPx = fixture.pivotPx,
        recording = recording,
    )

    private fun recording(impacts: List<AcousticImpactEvent>) = CaptureRecording(
        experimentType = fixture.experimentType,
        source = source,
        durationSec = durationSec,
        samples = fixture.samples,
        impacts = impacts,
        fps = fixture.fps,
        imageWidthPx = fixture.imageWidthPx,
        imageHeightPx = fixture.imageHeightPx,
        pxPerMeter = fixture.pxPerMeter,
        floorYPx = fixture.floorYPx,
        pivotPx = fixture.pivotPx,
    )
}
