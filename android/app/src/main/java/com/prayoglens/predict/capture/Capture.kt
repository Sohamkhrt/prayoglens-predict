package com.prayoglens.predict.capture

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.TrajectorySample
import kotlinx.coroutines.flow.Flow

/** Everything measured during CAPTURING; the input to the solvers. */
data class CaptureRecording(
    val experimentType: ExperimentType,
    val source: Source,
    val durationSec: Double,
    /** Vision track (empty for audio-only live bounce). */
    val samples: List<TrajectorySample>,
    /** Acoustic impacts (bounce only). Timestamps share the capture timeline. */
    val impacts: List<AcousticImpactEvent>,
    val fps: Double,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    val pxPerMeter: Double?,
    val floorYPx: Double?,
    val pivotPx: Point2D?,
    /** Pendulum length from the ID-badge lock; null = the solver measures it from the track. */
    val lengthM: Double? = null,
) {
    enum class Source { DEMO_REPLAY, LIVE }
}

/** Progress during CAPTURING; the last emission has [recording] set. */
data class CaptureSnapshot(
    val elapsedSec: Double,
    val durationSec: Double?,
    val samples: List<TrajectorySample>,
    val impacts: List<AcousticImpactEvent>,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    val floorYPx: Double?,
    val pivotPx: Point2D?,
    val recording: CaptureRecording? = null,
    /** Live runs: camera frames recorded so far (0 when the camera isn't recording). */
    val liveFrames: Int = 0,
) {
    val finished: Boolean get() = recording != null
}

/** One experiment run's data source: demo fixtures or the live sensors. */
interface CaptureSource {
    val experimentType: ExperimentType
    val source: CaptureRecording.Source

    /** In-plane calibration if this source already knows it (demo fixtures do). */
    val calibration: CalibrationLock?

    /** Cold flow; completes after emitting a snapshot whose [CaptureSnapshot.recording] is set. */
    fun capture(): Flow<CaptureSnapshot>

    /** Ask a running capture to wrap up now (student taps Stop / Skip). */
    fun finishEarly()
}

/** Releases camera/vision resources before reasoning (staged memory lifecycle, CLAUDE.md rule 3). */
fun interface VisionGate {
    suspend fun releaseVision()
}
