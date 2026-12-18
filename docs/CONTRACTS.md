# PrayogLens Predict — Frozen Contracts (schema v1)

These are the data contracts every module and the web sandbox agree on. They are **frozen**:
changing one means changing all three sources together and bumping `CONTRACT_SCHEMA_VERSION`.

| Source of truth | Path |
| --- | --- |
| Kotlin (`@Serializable`) | `android/core-physics/src/main/kotlin/com/prayoglens/contracts/Contracts.kt` |
| TypeScript mirror | `web-sandbox/src/contracts.ts` |
| This document | `docs/CONTRACTS.md` |

## Conventions

- **Units:** SI (m, s, m/s²) unless the field name says otherwise: `Px`, `Mm`, `Deg`, `Db`, `Pct`, `Ms`.
- **Image coordinates:** origin top-left, +x right, **+y down**.
- **Normalized curves** (`SketchPrediction`, `idealCurvePoints`, `measuredCurvePoints`): x = time
  across the capture window in 0..1.
  - Bounce: y = height in 0..1, where 1 = release height and 0 = floor. `predictedPeaks` are the
    apex heights *after* each bounce (the release itself is not a peak).
  - Pendulum: y = signed angle θ/θ0 in −1..1, where 1 = release side, 0 = hanging at rest.
    `predictedPeaks` are swing amplitudes |θ|/θ0 for each half-swing after release.
- **JSON:** `kotlinx.serialization` with `encodeDefaults = true`, `explicitNulls = true`,
  `ignoreUnknownKeys = true` (`ContractJson`). Nullable Kotlin fields are always present in JSON
  as `null`; TypeScript types them as `T | null`. Enums serialize as their exact name string.

## Kotlin definitions

```kotlin
const val CONTRACT_SCHEMA_VERSION: Int = 1

@Serializable enum class ExperimentType { BALL_BOUNCE, DAMPED_PENDULUM }

@Serializable data class Point2D(val x: Float, val y: Float)

@Serializable data class CalibrationLock(
    val pxPerMeter: Double,
    val planeConfidence: Float,      // 0..1, reference object lies in the motion plane
    val referenceObjectMm: Double,   // 40.0 (ball diameter) or 85.6 (ID badge long edge)
    val timestampMs: Long,
)

@Serializable data class SketchPrediction(
    val experimentType: ExperimentType,
    val normalizedPoints: List<Point2D>,
    val predictedPeaks: List<Float>, // normalized apex heights / swing amplitudes
)

@Serializable data class AcousticImpactEvent(
    val timestampSec: Double,
    val peakAmplitudeDb: Float,
    val snrDb: Float,
)

@Serializable enum class MisconceptionCode {
    LINEAR_BOUNCE_DECAY, ENERGY_CONSERVATION_ASSUMED, MASS_FALL_FALLACY,
    LARGE_ANGLE_SHM_BREAKDOWN, UNDAMPED_IDEAL_EXPECTATION, ACCURATE_INTUITION,
    INSUFFICIENT_DATA, // solver abstained (confidenceScore < 0.5) OR no prediction to compare
}

@Serializable enum class MassProbeAnswer { HEAVIER_FASTER, SAME, HEAVIER_SLOWER }

@Serializable data class GroundedFact(
    val key: String,       // e.g. "restitutionE", "heightRetainedPct", "periodDeviationPct"
    val value: Double,     // exact solver value
    val unit: String,
    val display: String,   // rounded text the coach may say, e.g. "0.78", "39%", "1.76 s"
)

@Serializable data class SocraticPromptPayload(
    val experimentType: ExperimentType,
    val misconceptionCode: MisconceptionCode,
    val confidenceScore: Double,
    val headline: String,              // always "Your Intuition vs. Nature"
    val observation: String,
    val socraticQuestions: List<String>,
    val nextStep: String,
    val facts: List<GroundedFact>,     // the ONLY numbers the coach may speak; empty when abstained
    val toneRules: List<String>,
)

@Serializable data class PhysicsResult(
    val experimentType: ExperimentType,
    val gMeasured: Double?,          // m/s^2
    val restitutionE: Double?,       // bounce only
    val energyLossPct: Double?,      // bounce only, (1 - e^2) * 100
    val dampingGamma: Double?,       // pendulum only, 1/s, theta0 * exp(-gamma t) cos(wt + phi)
    val releaseAngleDeg: Double?,    // pendulum only
    val periodMeasuredSec: Double?,  // pendulum only
    val periodIdealSec: Double?,     // pendulum only, 2*pi*sqrt(L/g)
    val rSquared: Double,
    val sketchRmse: Double?,         // null when no sketch was drawn
    val idealCurvePoints: List<Point2D>,
    val measuredCurvePoints: List<Point2D>,
    val misconceptionCode: MisconceptionCode,
    val confidenceScore: Double,     // < 0.5 => abstain: the coach must not quote numbers
    val measurementWarnings: List<String>,
)

@Serializable enum class SessionPhase {
    IDLE, CALIBRATING, PREDICTING, CAPTURING, RELEASING_VISION, REASONING_SLM, COACHING
}
```

`MassProbeAnswer`, `GroundedFact` and `SocraticPromptPayload` were added in Part 1. They are
additive, so the schema stays v1.

`GroundedFact`s are either `PhysicsResult` fields or fixed arithmetic transforms of them
(`heightRetainedPct = e²·100`, `periodDeviationPct = (T_measured/T_ideal − 1)·100`).

`PhysicsResult` is the **only** source of numbers. The SLM may paraphrase them; it never computes
them. The `NumericHallucinationGuardrail` (Part 5) checks every number in SLM output against these
fields and falls back to the grounded template coach on any mismatch.

## Session state machine

```text
IDLE ──► CALIBRATING ──► PREDICTING ──► CAPTURING ──► RELEASING_VISION ──► REASONING_SLM ──► COACHING
  ▲            │              │              │                │                    │              │
  └────────────┴──────────────┴──────────────┴────────────────┴────────────────────┴──────────────┘
                                   any phase may abort to IDLE
COACHING ──► CALIBRATING   ("Retest": releases the SLM kv-cache first)
```

| From | Allowed next |
| --- | --- |
| `IDLE` | `CALIBRATING` |
| `CALIBRATING` | `PREDICTING`, `IDLE` |
| `PREDICTING` | `CAPTURING`, `IDLE` |
| `CAPTURING` | `RELEASING_VISION`, `IDLE` |
| `RELEASING_VISION` | `REASONING_SLM`, `IDLE` |
| `REASONING_SLM` | `COACHING`, `IDLE` |
| `COACHING` | `CALIBRATING`, `IDLE` |

There is deliberately no `CAPTURING → REASONING_SLM` edge: vision memory must be released
(`RELEASING_VISION`) before the SLM loads. Encoded as `SessionPhase.allowedNext` /
`canTransitionTo()` in Kotlin and `ALLOWED_NEXT` / `canTransition()` in TypeScript.

## Fixture schema (`fixtures/*.json`)

```kotlin
@Serializable data class TrajectorySample(
    val frameIndex: Int, val tSec: Double,
    val xPx: Double?, val yPx: Double?,   // null = dropped frame
)

@Serializable data class FixtureGroundTruth(
    val g: Double,
    val restitutionE: Double? = null, val dropHeightM: Double? = null,
    val impactTimesSec: List<Double> = emptyList(), val apexHeightsM: List<Double> = emptyList(),
    val dampingGamma: Double? = null, val releaseAngleDeg: Double? = null, val lengthM: Double? = null,
    val periodMeasuredSec: Double? = null, val periodIdealSec: Double? = null,
    val releaseTimeSec: Double? = null,
)

@Serializable data class TrajectoryFixture(
    val schemaVersion: Int, val name: String, val experimentType: ExperimentType,
    val fps: Double, val imageWidthPx: Int, val imageHeightPx: Int,
    val pxPerMeter: Double, val referenceObjectMm: Double, val referenceObjectPx: Double,
    val pivotPx: Point2D?,       // pendulum only
    val floorYPx: Double?,       // bounce only: y where the ball's bottom touches the floor
    val jitterSigmaPx: Double, val droppedFrameIndices: List<Int>,
    val samples: List<TrajectorySample>, val groundTruth: FixtureGroundTruth,
)
```

## Vision detector model (`app/src/main/assets/models/ball_badge_int8.tflite`)

Optional asset. Without it, `LiteRtBackends.select()` returns `CV_FALLBACK` and `CvBlobDetector` does all detection.

- **Input 0:** NHWC `[1, H, W, 3]` RGB. H = W = 320 for the shipped model. The element type is `INT8`, `UINT8` or `FLOAT32`. Quantized inputs are fed `(c / 255) / scale + zeroPoint`. `FLOAT32` is fed `c / 255`.
- **Output 0:** `[1, N, 6]` rows after NMS. Each row is `(cx, cy, w, h, score, classId)`:
  - Box values are normalized to the input frame (0..1).
  - Class 0 is the ping-pong ball, class 1 is the ID badge.
  - Quantized outputs are dequantized with the tensor's own parameters.
- **Storage:** the asset must be uncompressed (`noCompress += "tflite"`) because it is memory-mapped.
- **Backend cascade:** QNN HTP (`NPU`) → LiteRT GPU (`GPU`) → LiteRT CPU with XNNPACK (`CPU_XNNPACK`) → `CV_FALLBACK`.
  - A backend counts only if it loads the model *and* completes one warm-up inference.
  - The HUD shows `ActiveDelegate.hudLabel`. `Selection.hudLine` adds the reason each skipped backend failed.

## Vision outputs

```kotlin
enum class ActiveDelegate(val hudLabel: String) { NPU, GPU, CPU_XNNPACK, CV_FALLBACK }
data class Detection(centerX, centerY, widthPx, heightPx, score, kind: TargetKind, angleDeg)
data class TrackedFrame(tSec, xPx?, yPx?, source: TrackSource, detection?, delegate: ActiveDelegate)
enum class TrackSource { NEURAL, CV_FALLBACK, BRIDGED, LOST }
```

- **Detection sizes:** these come from second moments, so they do not depend on rotation.
  - Ball: `widthPx` and `heightPx` are the fitted-ellipse diameters.
  - Badge: `widthPx` is the long side, `heightPx` the short side, and `angleDeg` the direction of the long side.
- **Gaps and track loss:** `KalmanTracker2D` bridges up to 5 consecutive missing frames (`BRIDGED`). On the 6th, the track is `LOST` and position is null.
- **Calibration:** `InPlaneAutoCalibrator` produces the existing `CalibrationLock`, plus `PendulumGeometry` (pivot, badge centre, `lengthM`) in pendulum mode.
- **Release:** `HybridObjectTracker.closeAndRelease()` / `VisionFrameAnalyzer.closeAndRelease()` close the interpreter and delegate and drop every reusable buffer. It must run during `RELEASING_VISION`, before `SlmEngine.load()`.
- **Live coordinates (`:app` `LiveVision`):** every point the app stores is in *upright* image pixels (buffer point rotated by CameraX `rotationDegrees`). Recorded `TrajectorySample`s are also levelled by `HorizonMath.levelingMatrix(rollAtRecordingStart, w/2, h/2)`, and their `tSec` starts at the capture start. The pendulum pivot is levelled with the same matrix.
- **Live recordings:** `CaptureRecording.lengthM` (nullable) carries the badge-lock pendulum length into `PendulumInput.lengthM`. Live bounce tracks are shifted onto the microphone timeline (`TimelineAligner`) before `BounceInput`, because flights are cut at acoustic impact times.

## Golden fixtures (generated by `fixtures/generate_fixtures.py`, seed 20261218)

| File | Contents |
| --- | --- |
| `bounce_pingpong_tile.wav` | 48 kHz mono 16-bit PCM, 2.90 s (a 6th impact would land at 2.98 s). 5 impacts from a 1.00 m drop, e = 0.78, g = 9.81, each followed by a −14 dB echo 25 ms later that the detector's refractory window must reject. Pink noise at −35 dBFS RMS plus a 50 Hz hum at −45 dBFS. Impact times are in `bounce_pingpong_trajectory.json → groundTruth.impactTimesSec` (same timeline). |
| `bounce_pingpong_trajectory.json` | 60 FPS ball-center track, 900 px/m, Gaussian jitter σ = 0.75 px clipped to ±1.5 px, 3 dropped frames (`xPx`/`yPx` = null). Ball released at t = 0.25 s. |
| `pendulum_large_angle.json` | 60 FPS bob track, L = 0.75 m, released from 28° after a 1.0 s static pre-release lock, γ = 0.04 s⁻¹, full nonlinear dynamics (RK4). |
| `pendulum_small_angle.json` | Same rig released from 10°. |
| `MANIFEST.json` | SHA-256 of every fixture, so regenerations can be checked for determinism. |
