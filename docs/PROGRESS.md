# PrayogLens Predict — Progress Log

Handoff log. Every Part appends what changed, how it was verified, and what the next Part needs.

## Part 0 — Bootstrap, frozen contracts, synthetic fixtures ✅ (2026-12-18)

### Files
- `CLAUDE.md` — engineering constitution, plus the Windows toolchain notes (JDK 21 pin, IPv4).
- `.claude/commands/verify.md`, `adb-profile.md`, `judge-audit.md` — `/verify`, `/adb-profile`, `/judge-audit`.
- `.gitignore`
- `android/` — Gradle 8.14.3 wrapper, AGP 8.13.2, Kotlin 2.2.21, version catalog `gradle/libs.versions.toml`.
  - `gradle.properties` pins `org.gradle.java.home` to the Android Studio JBR (JDK 21) and forces IPv4.
  - `local.properties` (untracked) points `sdk.dir` at `%LOCALAPPDATA%/Android/Sdk`.
  - `:core-physics` — **pure Kotlin/JVM** (no Android plugin), kotlinx.serialization, JUnit 5.
    Holds the frozen contracts: `src/main/kotlin/com/prayoglens/contracts/Contracts.kt`.
  - `:core-audio-dsp`, `:core-vision`, `:core-slm` — Android libraries (compileSdk 35, minSdk 26), JUnit 5,
    each `api(project(":core-physics"))`.
  - `:app` — Compose app (Material 3, BOM 2025.05.01), shell `MainActivity` only.
  - Every module's tests get `-Dprayog.fixtures=<repo>/fixtures`.
- `docs/CONTRACTS.md` — schemas, units, coordinate conventions, state machine, fixture schema.
- `web-sandbox/src/contracts.ts` — TypeScript mirror (the Vite project itself is created in Part 7).
- `fixtures/generate_fixtures.py` + generated `bounce_pingpong_tile.wav`, `bounce_pingpong_trajectory.json`,
  `pendulum_large_angle.json`, `pendulum_small_angle.json`, `MANIFEST.json`.

### Fixture ground truth (seed 20261218, byte-identical on re-run)
| Fixture | Key values |
| --- | --- |
| Bounce (WAV + trajectory share one timeline) | release 0.25 s, drop 1.00 m, e = 0.78, g = 9.81; impacts at 0.7015, 1.4059, 1.9553, 2.3839, 2.7181 s; apexes 0.6084, 0.3702, 0.2252, 0.1370, 0.0834 m; dropped frames 40, 84, 117 |
| WAV | 2.90 s, noise floor −35.2 dBFS, impact peaks −6.1 → −15.3 dBFS, −14 dB echo 25 ms after each impact |
| Pendulum 28° | L = 0.75 m, γ = 0.04 s⁻¹, release at 1.0 s, T_measured 1.7567 s vs T_ideal 1.7373 s (+1.1%) |
| Pendulum 10° | same rig, T_measured 1.7399 s (+0.15%) |

### Verification
- `./gradlew tasks` exits 0 on JDK 21 (see final Part 0 entry below for the run).
- `:core-physics:test` — `ContractsTest`: JSON round-trip, state-machine edges, all fixtures decode against the schema.

### Decisions for later Parts
- Contracts live in `:core-physics` (package `com.prayoglens.contracts`) so every module shares one copy.
- AndroidX versions are held at the last lines that compile against compileSdk 35 (core 1.16, activity 1.10,
  lifecycle 2.8, Compose BOM 2025.05). Moving to compileSdk 36 would allow newer ones.
- `INSUFFICIENT_DATA` was added to `MisconceptionCode` for clean abstention (`confidenceScore < 0.5`).
- `PhysicsResult` gained `periodMeasuredSec` / `periodIdealSec` for the pendulum.

### Part 0 exit gate (verified 2026-12-18)
- `./gradlew tasks`: BUILD SUCCESSFUL, exit 0 (JDK 21 daemon).
- `./gradlew :core-physics:test :app:assembleDebug testDebugUnitTest`: BUILD SUCCESSFUL. ContractsTest 3/3 passed; `app-debug.apk` built, so every catalog dependency resolves.

## Part 1 — Deterministic physics solvers & misconception classifier ✅ (2026-12-18)

### Files (all in `android/core-physics/src/`)
- `main/.../physics/Numerics.kt` — Gaussian elimination, least squares, linear fit, R², RMSE, interpolation.
- `main/.../physics/BouncePhysicsSolver.kt` — `BounceInput` → `PhysicsResult`.
  - e from audio Δt (ln Δt_n vs n regression; latency cancels; echoes < 90 ms dropped).
  - g from a joint shared-curvature parabola fit over all complete vision arcs.
  - Apex heights h_n = gΔt²/8, energy loss (1 − e²)·100, measured + elastic ghost curves.
  - Works audio-only (g = null, warning), vision-only (impacts from track minima, e from arc root spans) or fused.
- `main/.../physics/PendulumPhysicsSolver.kt` — `PendulumInput` → `PhysicsResult`.
  - Release from the 1 s static lock (back-dated by the from-rest lag); length inferred if not given.
  - Half-period zero crossings, each corrected with the large-amplitude series; γ from the ln(peak) slope.
  - g = L(ω_d² + γ²). Flags > 15° releases. `detectRelease()` exposed for the HUD.
- `main/.../physics/MisconceptionDiagnoser.kt` — fills `sketchRmse` and `misconceptionCode` (decision order in KDoc).
- `main/.../physics/SocraticPayloadBuilder.kt` — grounded, shame-free `SocraticPromptPayload`; numbers only from facts.
- `main/.../contracts/Contracts.kt` — added `MassProbeAnswer`, `GroundedFact`, `SocraticPromptPayload` (mirrored in TS + docs).
- `test/.../physics/` — `TestSupport` (fixture loader, RK4 pendulum synthesizer, sketch builders) and 4 test classes.

### Test metrics — `./gradlew :core-physics:test`: 58 tests, 0 failures, 1.76 s
| Class | Tests |
| --- | --- |
| ContractsTest | 3 |
| BouncePhysicsSolverTest | 21 (incl. 50-seed ±2 ms jitter and 40-case random e/h0 property tests) |
| PendulumPhysicsSolverTest | 15 (incl. 16 random RK4 rigs, 5–35°, L 0.4–1.0 m) |
| MisconceptionDiagnoserTest | 14 |
| SocraticPayloadTest | 5 (shame-free wording; every spoken number is a grounded fact) |

### Measured accuracy on the golden fixtures
| Quantity | Truth | Measured | Error |
| --- | --- | --- | --- |
| e, audio only | 0.78 | 0.7800 | < 0.001% |
| e, vision only | 0.78 | 0.7800 | < 0.01% |
| g, bounce (fused) | 9.81 | 9.832 | +0.22% (R² 0.99998) |
| g, pendulum 28° | 9.81 | 9.809 | −0.01% (the naive 4π²L/T² would give 9.59, −2.2%) |
| g, pendulum 10° | 9.81 | 9.811 | +0.01% |
| γ, 28° / 10° | 0.040 | 0.0398 / 0.0394 | −0.4% / −1.6% |
| release angle | 28° / 10° | 28.02° / 10.02° | 0.02° |

### Decisions for later Parts
- `INSUFFICIENT_DATA` also means "no prediction to compare" (confident measurement, no sketch).
- LARGE_ANGLE_SHM_BREAKDOWN is measurement-driven (> 15° and T > 1.005·T_ideal) and outranks sketch-based codes,
  because a sketch cannot encode period.
- The Part 5 guardrail should validate SLM numbers against `SocraticPromptPayload.facts`, which includes derived
  values (`heightRetainedPct`, `periodDeviationPct`) the template coach already says.
- `:core-physics` is a JVM module, so `testDebugUnitTest` does not run it; `/verify` must include `:core-physics:test`.

## Part 2 — `:core-audio-dsp` acoustic Δt + stereo curve sonification (DONE, 2026-12-18)

### Files (all under `android/core-audio-dsp/src/`)
- `main/AndroidManifest.xml` — declares `RECORD_AUDIO` (requested at runtime by `:app`).
- `main/.../audio/Biquad.kt` — RBJ biquad; two cascaded 600 Hz Butterworth high-passes (24 dB/oct).
- `main/.../audio/Fft.kt` — radix-2 FFT with precomputed twiddles and a Hann window.
- `main/.../audio/WavReader.kt` — 16-bit PCM RIFF reader (stereo is downmixed); also used by Demo Replay Mode.
- `main/.../audio/AcousticBounceDetector.kt` — pure Kotlin, streaming, no Android imports.
  - Each 64-sample hop (1.33 ms) computes hop energy plus log-spectral flux from a 256-point frame.
  - Adaptive floor: 0.5 s median of energy, and median + 8·MAD of flux. Refreshed every 8 hops.
  - Trigger needs flux above threshold, energy ≥ floor + 12 dB, and the 90 ms refractory window to have passed.
  - The onset is back-dated to the first sample at 20% of the high-passed peak.
  - Impulsiveness gate: RMS 8–18 ms after the onset must be below 20% of the peak. This rejects steady noise, voice and level steps.
  - Timestamps count samples since stream start, so constant OS latency cancels in `intervals()`.
- `main/.../audio/CurveSonifier.kt` — pure PCM synthesizer.
  - Left ear: a triangle wave following the prediction. Right ear: a 3-partial harmonic tone following the measurement, plus 3 kHz clicks at impacts.
  - Pitch f = 220·4^y Hz (pendulum uses (y+1)/2).
  - When the two curves diverge by more than 1 semitone, a 4–8 Hz tremolo appears, up to 35% depth.
  - Hard ceiling 0.95.
- `main/.../audio/CurveSonifierPlayer.kt` — static stereo float `AudioTrack` (USAGE_MEDIA / CONTENT_TYPE_SONIFICATION).
- `main/.../audio/LiveAudioCaptureEngine.kt` — `AudioRecord` at 48 kHz, mono, PCM_16BIT.
  - Source order: UNPROCESSED, then VOICE_RECOGNITION, then MIC.
  - 10 ms reads on `Dispatchers.IO`, exposed as a cold `Flow<AcousticImpactEvent>`.
  - Cancelling the collector stops and releases the recorder in `finally`. Throws `SecurityException` without permission.
- `test/.../audio/` — `AudioTestSupport` (fixture loader, synthetic scene builder) plus 3 test classes.

### Test metrics — `./gradlew :core-audio-dsp:testDebugUnitTest`: 35 tests, 0 failures, 5.5 s
| Class | Tests |
| --- | --- |
| AcousticBounceDetectorTest | 20. Covers: the WAV fixture; 5 chunk sizes (1 to 1M samples) giving identical output; latency padding; echoes; voice; hum; NaN/clipping; reset; 12 random bounce trains |
| CurveSonifierTest | 11. Covers: pitch mapping and glide; L/R routing; ceiling under 3× overdrive; click placement; tremolo; pendulum range; determinism; PCM16 |
| DspPrimitivesTest | 4. Covers: WAV decode/downmix/reject; high-pass response (50 Hz < −60 dB, 3 kHz ±0.5 dB); FFT bin and magnitude |

### Measured on `fixtures/bounce_pingpong_tile.wav` (−35 dBFS pink noise, 50 Hz hum, +25 ms echoes)
- Impacts: 5 of 5 detected, 0 false positives; the echoes are rejected.
- Onset error: −0.003, +0.036, +0.019, −0.003 and +0.004 ms. SNR 24.5–32.9 dB.
- Δt error: +0.040, −0.017, −0.022 and +0.007 ms. Maximum 0.040 ms against the 8 ms budget.
- Cost: 116 ms per 2.9 s clip on the desktop JVM, about 4% of real time.
- Sonifier peaks stay ≤ 0.95 (0.35 at default levels); output is interleaved L/R float.

### Gate — `./gradlew :core-physics:test testDebugUnitTest lintDebug assembleDebug`
- BUILD SUCCESSFUL. Tests: 58 in `:core-physics` and 35 in `:core-audio-dsp`.
- Lint: 0 errors. `core-audio-dsp` has the one usual warning (compileSdk 36 available).

### Decisions for later Parts
- Use the bundled WAV through `AcousticBounceDetector.detectAll` in Demo Replay Mode (Part 3), so the demo path matches the live path.
- `:app` must request `RECORD_AUDIO` before collecting `LiveAudioCaptureEngine.impacts()`. Audio capture holds no vision memory, so it may keep running through CAPTURING.
- Bounces closer than 90 ms apart are rejected by design (refractory window). The solver already needs ≥ 3 impacts.

## Part 3 — `:app` Phase A capture & AR UI (DONE, 2026-12-18)

### Build changes
- `gradle/libs.versions.toml` adds CameraX 1.4.2 (the newest line that compiles against SDK 35), `lifecycle-runtime-compose` and `kotlinx-coroutines-test`.
- `app/build.gradle.kts` bundles `fixtures/` as assets for Demo Replay; `ignoreAssetsPattern` keeps out `*.py`.
- `AndroidManifest.xml` adds the CAMERA permission and marks camera, microphone and gyroscope as optional `uses-feature`. The activity is locked to portrait (`portrait`).

### Files (all under `android/app/src/main/java/com/prayoglens/predict/`)
- `sensors/HorizonMath.kt` — pure attitude math.
  - Roll and pitch come from the up vector.
  - `levelingMatrix`: a 3×3 homography that maps screen pixels to gravity-leveled pixels; Part 4 applies it to tracked points.
  - `overlayRotationDeg` is its inverse, used to draw the overlay.
  - Tilt warning when roll or pitch exceeds 12°.
  - `ComplementaryGravityFilter` (gyroscope + accelerometer) is the fallback when there is no rotation-vector sensor.
- `sensors/ImuHorizonStabilizer.kt` — sensor sources in order: `TYPE_ROTATION_VECTOR`, then accelerometer + gyroscope fusion, then accelerometer alone with a low-pass filter. Exposes a `StateFlow<Horizon>`.
- `sketch/SketchMath.kt` — `PlotFrame` (maps between normalized and screen space for both curve conventions).
  - Catmull-Rom smoothing; strokes cleaned to monotone x, 200 samples, clamped.
  - Prediction from peak taps.
  - `fromKeepFraction`: the accessible slider prediction.
  - Curves synthesized from peaks; floor-touch detection.
- `capture/` — `CaptureSource` interface and `VisionGate`.
  - `DemoReplayCaptureSource` replays a fixture in real time and pushes the WAV through the real `AcousticBounceDetector`.
  - `LiveAudioBounceCaptureSource`: microphone-only bounce timing. Stops on Stop, after 12 s, or 1.2 s after the last of at least 3 impacts.
  - `CaptureSourceFactoryImpl`.
- `session/SessionController.kt` — the strict state machine.
  - Every move goes through `SessionPhase.canTransitionTo` and is logged.
  - RELEASING_VISION waits for `VisionGate.releaseVision()` before reasoning starts.
  - Errors return to IDLE with a shame-free notice.
- `session/PhysicsPipeline.kt` — recording → solver → `MisconceptionDiagnoser` → `SocraticPromptPayload`.
- `session/SessionViewModel.kt` — wires the controller; plays "Hear the Difference" through `CurveSonifier` and `CurveSonifierPlayer`.
- `camera/CameraSession.kt` — binds the CameraX preview. `releaseVision()` freezes the last frame as the coaching backdrop, then calls `unbindAll()`.
- `ui/` covers:
  - `LabTheme` (dark, high contrast);
  - `PredictCanvasOverlay` (draw mode, or tap peak markers);
  - `ThreeCurveArOverlay`, drawing three curves at once: dashed amber = prediction, solid cyan with pulsing impact ripples = measured, dotted violet = ideal;
  - `CurveLegend`, `CaptureReplayView`, `CameraBackdrop` and `SessionScreens`.
  - Screens: home with the Demo Replay toggle, set-up with the bubble-level tilt indicator, predict (canvas, slider, mass probe), observe (replay or live, with monospace telemetry), explain (overlay, Hear the Difference, grounded payload).

### Accessibility
- Every control is a Material button, chip, switch or slider, or a `selectable`/`toggleable` row with a role. Primary buttons are 56 dp.
- Canvases carry a `contentDescription` that describes their state. Telemetry and tilt use polite live regions.
- The slider lets screen-reader users predict without drawing.
- The curves differ by stroke pattern as well as color.

### Test metrics — `./gradlew :app:testDebugUnitTest`: 39 tests, 0 failures
| Class | Tests |
| --- | --- |
| HorizonMathTest | 13: roll sweep, pitch, 12° limit, leveling matrix, overlay inverse, filter convergence, gyro tracking, drift correction |
| SketchMathTest | 8: PlotFrame round trip, Catmull-Rom interpolation, stroke cleaning, taps, keep-fraction peaks, pendulum curve |
| CaptureSourceTest | 6: demo replay on virtual time (5 of 5 impacts within 2 ms, nothing revealed ahead of the clock), skip, live settle/stop/timeout, microphone error |
| SessionControllerTest | 12. See the details below the table. |

SessionControllerTest details:
- Full demo run in exact phase order, with vision released once, inside RELEASING_VISION.
- Bounce numbers: e 0.78, g ≈ 9.81.
- Diagnoses: ENERGY_CONSERVATION_ASSUMED for a too-slow decay; LARGE_ANGLE_SHM_BREAKDOWN for the pendulum.
- Illegal transitions throw.
- Inputs are locked per phase; abort, retest, and live audio-only bounce (g = null) are covered.
- Microphone denied and empty capture both return home with a shame-free notice.

### Gate — `./gradlew :core-physics:test testDebugUnitTest lintDebug assembleDebug`
- BUILD SUCCESSFUL. Tests: 58 physics, 35 audio, 39 app.
- Lint: 0 errors.
- New app warnings: `LockedOrientationActivity` and `DiscouragedApi`, both from the deliberate portrait lock that `HorizonMath` needs.
- `app-debug.apk` is 12.4 MB. It contains the 5 fixture assets and no `.py` files.

### Not verified / decisions for later Parts
- Not run on a device: there is no device or emulator image on this machine. Drawing, camera binding, the frozen frame and stereo playback still need checking on hardware.
- Live pendulum reports "unavailable — use Demo Replay" until the `:core-vision` tracker (Part 4) provides a track. Part 4 should add a live `CaptureSource` and apply `HorizonMath.levelingMatrix` to tracked points.
- Live bounce is audio-only, so g stays null. Part 4's track will give g through the existing `BounceInput.trajectory` field.
- REASONING_SLM currently runs the deterministic pipeline. Part 5 adds the SLM call in that phase, after the camera is released.
- Fonts: the system sans-serif and monospace families stand in for Atkinson Hyperlegible, because bundling that font means downloading its files.

## Part 4 — `:core-vision`: delegate cascade, hybrid tracker, in-plane calibration ✅

### Files
All under `android/core-vision/src/main/kotlin/com/prayoglens/vision/`:
- `VisionTypes.kt`: `TargetKind`, `ActiveDelegate` (HUD labels `NPU`, `GPU`, `CPU_XNNPACK`, `CV_FALLBACK`), oriented `Detection`, `TrackedFrame`, `TrackSource`, packed I420 `YuvFrame`, and `YuvFrames.fromPlanes` (strided YUV_420_888 → packed, reusable).
- `KalmanTracker2D.kt`: state [x, y, vx, vy, ay].
  - Bridges up to 5 missing frames; on the 6th the track is `LOST`.
  - A per-axis manoeuvre gate soft-resets position and velocity on a bounce or release, keeping gravity.
  - `peek()` predicts without changing state.
  - Presets: `forBall()` and `forPendulum()`.
- `CvBlobDetector.kt`: the model-free fallback detector.
  - Colour masks: orange or white ball, white badge. Frame differencing adds a motion cue.
  - Grid connected components, then a rotation-invariant shape test from second moments (fill ratio, aspect).
  - Full-resolution re-measure with pixel centres at +0.5.
  - A 16-ray ring check rejects squares and other non-circular clutter.
  - Scratch buffers are reused, and `release()` drops them.
- `NeuralDetector.kt`:
  - `ModelRunner` interface.
  - `YuvTensorConverter`: YUV → RGB 320×320 in INT8, UINT8 or FLOAT32 quantization.
  - `DetectionDecoder`: decodes `[1, N, 6]` output rows.
  - `NeuralDetector` owns the runner and the reusable input buffer.
- `DelegateSelector.kt`: ordered cascade. A backend counts only after it loads and finishes a warm-up inference; failure reasons go into `hudLine`.
- `LiteRtBackends.kt`: the real backends.
  - QNN HTP delegate (`com.qualcomm.qti:qnn-litert-delegate:2.53.0`, gated on `checkCapability(HTP_RUNTIME_QUANTIZED)`).
  - LiteRT GPU via `CompatibilityList`.
  - XNNPACK CPU with 4 threads.
  - The asset is memory-mapped; a missing asset means `CV_FALLBACK`.
- `HybridObjectTracker.kt`: neural detection first, then CV fallback (on low confidence or no model), then the Kalman filter.
  - A delegate that throws mid-session is closed and never retried.
  - `closeAndRelease()` closes the interpreter and delegate, drops the input tensor and CV buffers, and resets the filter. It is idempotent, and `process()` throws afterwards.
- `InPlaneAutoCalibrator.kt`:
  - Ball: median diameter over 15 stable frames. Size jumps and elongated blobs break the streak.
  - Badge: 1 s static lock, scale from both sides, and a per-frame plus median aspect check that rejects Z-axis tilt.
  - A pivot tap gives `lengthM`. Hints are shame-free.
- `VisionFrameAnalyzer.kt`: CameraX `ImageAnalysis.Analyzer` → tracker. It reuses its frame, has its own `closeAndRelease()`, and closes every frame it receives after release.

Other changed files:
- `android/core-vision/build.gradle.kts`: adds LiteRT 1.4.2, LiteRT GPU, the QNN delegate and camera-core.
- `android/gradle/libs.versions.toml`: entries for `litert`, `litert-gpu` and `qnn-litert-delegate`.
- `android/app/build.gradle.kts`: `noCompress += "tflite"`.
- `docs/CONTRACTS.md`: new sections for the detector model I/O and the vision outputs.
- `AppScreenshotTest.kt`: lint fix (no `StateFlow.value` inside composition) and coroutine opt-in.
- `DemoReplayCaptureSource.kt`: removed an always-true condition.

### Tests
`android/core-vision/src/test/kotlin/com/prayoglens/vision/` holds 34 tests, all passing.
- `KalmanTracker2DTest` (8):
  - Fixture dropped frames 40, 84 and 117 are bridged within 3 px of the analytic trajectory (y) and 2 px (x).
  - Filtered RMS beats raw RMS away from impacts.
  - g is learned from the track alone to within ±0.8 m/s².
  - 5 consecutive drops are bridged within 5 px; the 6th gives LOST, and the next measurement re-initializes.
  - The filter re-converges within 2 frames of every bounce.
  - `peek` does not mutate state.
  - The pendulum preset bridges 3 frames at peak swing speed within 4 px.
  - Circular motion with periodic drops stays within 4 px.
- `InPlaneAutoCalibratorTest` (9):
  - Ball at 600, 900 and 1500 px/m: scale error under 2%.
  - Streak resets on a size jump or blur.
  - Badge: scale under 2% and L = 0.75 m ±2% after a ≥1 s lock; moving or missing frames restart the lock; a tilted badge is refused with a hint; locking waits for the pivot tap.
  - End to end on anti-aliased rendered frames through `CvBlobDetector`: ball and badge both under 2%.
- `CvBlobDetectorTest` (6): centre within 0.3 px and diameter within 2%; white ball; squares and streaks rejected; rotated badge sides within 2% at 0°, 17°, 28° and 90°; hint preference; `release()` frees everything.
- `HybridObjectTrackerTest` (5):
  - CV-only tracking of the rendered bounce fixture: centre error under 0.5 px, the 3 dropped frames bridged within 3 px, 0 frames lost.
  - Neural to CV on low confidence.
  - A crashing delegate is closed once and never retried.
  - `closeAndRelease()` takes retained bytes to 0, closes the runner exactly once, is idempotent, and makes `process()` throw.
- `DelegateSelectorTest` (6): NPU used when available; NPU → GPU → XNNPACK cascade with recorded reasons; all failing gives `CV_FALLBACK`; a runner reporting the wrong backend is rejected; YUV → tensor quantization; output decoding.

### Gate
`./gradlew :core-physics:test :core-vision:test testDebugUnitTest lintDebug assembleDebug`: BUILD SUCCESSFUL.
- Tests: 58 physics, 35 audio, 34 vision (×2 variants under `:core-vision:test`), 39 app. 0 failures.
- Lint: 0 errors, 7 warnings. The 2 lint errors from the earlier screenshot test are fixed.
- `app-debug.apk` is 44.2 MB, up from 12.4 MB. Almost all of the growth is LiteRT CPU/GPU native libraries for 4 ABIs, plus the arm64-only QNN delegate (1.3 MB). Release builds should use ABI splits or an App Bundle.

### Not verified / decisions for later Parts
- No `.tflite` model ships, so the app runs `CV_FALLBACK` until `assets/models/ball_badge_int8.tflite` (contract in CONTRACTS.md) is added. The NPU, GPU and XNNPACK paths compile against the real APIs but have not run on a device.
- The QNN HTP runtime libraries (`qnn-runtime`, 84 MB) are not bundled. On Snapdragon devices without them, the NPU attempt fails its capability check and the cascade moves to GPU.
- The tracker was wired into the app afterwards; see "Part 4b" below.

## Part 4b — live camera wiring into `:app` ✅ (2026-12-18)

### What a live run does now
1. **Setup (CALIBRATING):** CameraX binds Preview + `ImageAnalysis` (YUV_420_888, keep-only-latest, own thread). `LiveVision` builds the tracker on the first frame through `LiteRtBackends.select` (NPU → GPU → XNNPACK → CV) and feeds `InPlaneAutoCalibrator`. The Setup card shows the calibrator's hint and progress, then "Scale locked" with px/m (and pendulum length). The lock goes to `SessionController.lockCalibration`.
   - Pendulum: tap the preview to mark the pivot (FILL_CENTER tap → image mapping). "Predict next" stays disabled until the badge locks.
   - Bounce: if the ball never locks, the button reads "Continue with bounce timing only" (audio Δt still works, rule 4).
2. **Observe (CAPTURING):** the overlay draws the tracked point (faded when Kalman-bridged) and the pivot line; the HUD shows the active delegate line; telemetry shows recorded frames.
   - Points are rotated from sensor to upright with `rotationDegrees`, then levelled with `HorizonMath.levelingMatrix` using the IMU roll at recording start.
   - Bounce: the camera track is put on the microphone timeline by `TimelineAligner` (median offset between the ball's floor touches and the acoustic impacts), so `BounceInput.trajectory` measures g.
   - Pendulum: `LivePendulumCaptureSource` records until Done (or 20 s) and passes pivot, px/m and `lengthM` to `PendulumInput`.
3. **RELEASING_VISION:** the `VisionGate` unbinds CameraX (analyzer closed), then `LiveVision.closeAndRelease()` closes the tracker (interpreter, delegate, buffers) before reasoning.

### Files
- New, `app/src/main/java/com/prayoglens/predict/`:
  - `vision/LiveVision.kt`: tracker owner and `VisionFrameSink`; modes OFF/CALIBRATING/TRACKING/RECORDING; `StateFlow<Status>`; `VisionRecorder` + `VisionRecording`; `TrackerFactory`.
  - `vision/FrameGeometry.kt`: buffer → upright rotation; FILL_CENTER `PreviewMapping`.
  - `capture/LivePendulumCaptureSource.kt`, `capture/TimelineAligner.kt`.
  - `ui/VisionOverlay.kt`: tracked point, pivot crosshair, contentDescription.
- Changed:
  - `core-vision/.../VisionFrameAnalyzer.kt`: now hands frames, `rotationDegrees` and timestamp to a `VisionFrameSink` (tracking moved to `LiveVision`).
  - `camera/CameraSession.kt`: binds `ImageAnalysis`; unbind/release close the analyzer; `shutdown()` stops the analyzer thread.
  - `capture/LiveAudioBounceCaptureSource.kt`: optional `VisionRecorder`; fused, aligned recording with `pxPerMeter`.
  - `capture/Capture.kt`: `CaptureRecording.lengthM`, `CaptureSnapshot.liveFrames`.
  - `capture/CaptureSourceFactoryImpl.kt`: live pendulum source.
  - `session/SessionController.kt`: `lockCalibration(lock)`; live pendulum needs the lock to leave CALIBRATING; reworded the no-camera notice.
  - `session/SessionViewModel.kt`: owns `LiveVision`, prepares it on CALIBRATING, releases it on IDLE / vision gate / onCleared; forwards roll and pivot taps.
  - `session/PhysicsPipeline.kt`: passes `lengthM`.
  - `ui/SessionScreens.kt`: calibration card, pivot tap, overlay, delegate HUD, frame telemetry.

### Tests (13 new, `app/src/test/kotlin/com/prayoglens/predict/`)
- `LiveVisionTest` (6): rotation and preview mapping; ball calibration from rotated synthetic YUV frames (scale within 2%, CV_FALLBACK HUD); levelled samples on the capture timeline (roll 10°); badge lock + pivot tap gives L = 0.40 m; release frees buffers and ignores late frames; pivot ignored outside a run.
- `LiveCaptureTest` (7): floor touches line up with impacts and the clock offset is recovered for −90…+120 ms lags; fused bounce gives g = 9.81 ± 0.3 and e = 0.78 ± 0.02 from the fixture; uncalibrated camera stays audio-only; live pendulum period within 1% and release angle 28° ± 1°; too-short track is refused; the session waits for the badge lock and releases vision once, in RELEASING_VISION; factory builds both live sources.

### Gate
`./gradlew :core-physics:test :core-vision:test testDebugUnitTest lintDebug assembleDebug`: BUILD SUCCESSFUL in 1m 27s.
- Tests: 58 physics, 35 audio, 68 vision (34 × 2 variants), 52 app. 0 failures.
- Lint: 0 errors, 8 warnings (all pre-existing kinds: SDK level, orientation lock, manifest).
- `app-debug.apk`: 44.4 MB.

### Not verified
- Not run on a phone: camera binding, real frame rates, tap-to-pivot accuracy and the delegate cascade are covered only by JVM tests with synthetic frames and scripted recorders.
- Preview/analysis aspect: the tap and overlay mapping assume both use the default 4:3 output.
- Still no `.tflite` model, so live runs use `CV_FALLBACK`.

## Part 5 — `:core-slm`: coach, guardrail, voice, PDF report, phase handoff ✅ (2026-12-18)

### What a run does now
After analysis the session releases vision (unbind CameraX → close tracker → GC hint → log Phase A RSS), then the coach runs, then Phase B RSS is logged. The coach is the on-device `.litertlm` model when one is sideloaded and the phone is not thermally critical; otherwise the grounded template coach answers instantly. Every model reply passes `NumericHallucinationGuardrail` before the student (or TTS) sees it; a failure is logged to telemetry and replaced by the verified template. The Coaching screen shows an honest mode badge, EN/हि chips, speak / listen / typed answer, and "Save lab report (PDF) to share".

### Files
- `:core-slm` (new, `com.prayoglens.slm`): `CoachTypes`, `SlmEngine` (+ `ThermalGate`, `CoachTelemetry`), `NumericHallucinationGuardrail`, `GroundedDeterministicCoach` (EN + HI), `SlmPromptBuilder`, `ModelLocator`, `GuardedCoach`, `LiteRtLmEngine`.
- `:app`: `handoff/PhaseHandoffCoordinator`, `handoff/AndroidCoachHooks`, `voice/OfflineVoiceController`, `report/LabReportData`, `report/LabReportPdfExporter`, `session/CoachGateway`; edited `SessionController`, `SessionViewModel`, `SessionScreens`, `AndroidManifest` (FileProvider), `res/xml/file_paths.xml`.
- Build: `gradle/libs.versions.toml`, `core-slm/build.gradle.kts`, `app/build.gradle.kts`.

### Tests
- `:core-slm`: 45 (34 guardrail incl. EN/HI template self-consistency, 11 GuardedCoach/prompt/locator).
- `:app`: 21 new (handoff order, vision-before-model, kv-cache reset on Retest, hallucination fallback, Hindi re-coach, RSS reader, voice planner, residual maths, report layout/pixels).
- Full gate `:core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug`: exit 0, 240 test cases, 0 failures. Debug APK 96.6 MB.

### Decisions
- Guardrail tolerance is ±2% (CLAUDE.md) rather than the blueprint's 2.5%: stricter, satisfies both.
- Kotlin bumped 2.2.21 → 2.4.0: every LiteRT-LM release carries Kotlin 2.4 metadata.
- LiteRT-LM pinned to 0.19.1: 0.20+ pull LiteRT 2.x, which removed `Delegate`/the gpu package that `:core-vision` uses. 0.19.1 keeps LiteRT 1.4.2. Streaming API there is `sendMessageAsync`.
- Guava added to `:app` (ListenableFuture no longer arrives transitively).
- Sideload path: `/Android/data/<package>/files/models/*.litertlm` (≥ 50 MB).
- Report PDF: Robolectric has no `PdfDocument`, so tests draw the page onto a bitmap canvas (layout, margins, curve colours); only the thin file-writing wrapper is untested here.

### Not verified (needs a device)
`LiteRtLmEngine` with a real model (load time, tokens/s), TTS/STT offline packs, thermal status, the `%PDF` file and share sheet, and real Phase A/B RSS numbers.

### Next: Part 6

## Part 6 — HackTracker HUD, PrayogMetrics logging, ADB stress harness ✅ code + gate (2026-12-18); phone stress run pending

### What a run does now
A debug or release build can show a profiling overlay ("HackTracker") from the small 48 dp "HUD" chip under the phase
header. It shows the memory phase and run number, vision fps and delegate, the acoustic Δt sync offset, SLM tokens/s,
guardrail status, native/dalvik heap, process RSS, thermal level and an offline badge. The same values are logged to
logcat under `PrayogMetrics`. Debug builds also accept launch extras (`--ez hud true`, `--ei stress_cycles N`,
`--es stress_experiment bounce|pendulum`) so `scripts/stress_test_adb.sh` can drive N Demo Replay cycles
(Phase A → Phase B → Retest) through the real `SessionController` and rewrite the stress block of `docs/BENCHMARKS.md`.

### Files
- `:app` new: `metrics/HackMetrics.kt` (values, `MemoryPhase`, `GuardrailStatus`, `OfflineBadge`, `MetricsFormat`),
  `metrics/HackMetricsMonitor.kt` (`DeviceProbe` interface, state → metrics, `PrayogMetrics` log lines),
  `metrics/AndroidDeviceProbe.kt`, `ui/HackTrackerHud.kt`, `stress/StressRunner.kt` (`PrayogStress` lines:
  `START`, `CYCLE i/N ok`, `DONE` / `FAIL`).
- `:app` edited: `MainActivity` (debug-only extras), `SessionController` (`onPhaseChanged` callback: a `StateFlow`
  conflated fast transitions, so phase logging hooks the controller directly), `SessionViewModel`, `SessionScreens`
  (HUD placed 56 dp down, below "Step n of 4"), `capture/CaptureSourceFactoryImpl`, `capture/LiveAudioBounceCaptureSource`.
- Tests: `HackMetricsTest`, `StressRunnerTest`, `HackTrackerHudTest`, and the `09_profiling_hud` case in `AppScreenshotTest`.
- `scripts/stress_test_adb.sh` (exit 0 = all cycles, 0 crashes, 0 OOMs; 1 = failure; 2 = bad usage / no device).
- `docs/BENCHMARKS.md` (JVM-measured numbers; the on-device block is written only by the script).
- `docs/screenshots/09_profiling_hud.png`.

### HUD layout fix found by the screenshot check
The first `09_profiling_hud` render showed a tall, see-through panel (one label line + one value line per metric, and
Material's 24 sp body line height) that covered "Hear the Difference" and the language chips and was hard to read over
the curves. The panel is now opaque (`LabColors.Surface`), one line per metric with a 14 sp line height, 292 dp wide.
Measured content box: 272 × 160 dp. It now sits inside the curve card, clear of the phase header and every control.
`HackTrackerHudTest.panelIsCompactSoItStaysAboveTheCoachingControls` guards the size (≤ 292 × 220 dp), and the
pass-through test now taps the panel's real centre instead of a fixed pixel. The screenshot test uses the app's own
placement (56 dp top, 8 dp end padding).

### Test metrics
Part 6 tests in `:app`: HackMetricsTest 10, StressRunnerTest 4, HackTrackerHudTest 4 (incl. 48 dp toggle, touches pass
through the panel, panel size limit).

Gate `./gradlew :core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug`:
BUILD SUCCESSFUL, 293 test cases, 0 failures.

| Module | Tests |
| --- | --- |
| `:core-physics` | 58 |
| `:core-audio-dsp` | 35 |
| `:core-vision` | 34 × 2 variants |
| `:core-slm` | 45 |
| `:app` | 87 |

- Lint: 0 errors (warnings: `app` 7, `core-audio-dsp` 1, `core-slm` 1, `core-vision` 1; same kinds as Part 5).
- Debug APK: 96.8 MB.
- `./gradlew :app:testDebugUnitTest -Pscreenshots`: BUILD SUCCESSFUL; `09_profiling_hud.png` checked by eye.
- `scripts/stress_test_adb.sh`: `bash -n` clean; with no device attached it exits 2 with a clear message.

This gate ran on Linux (OpenJDK 21, Android SDK platform 35 / build-tools 35.0.0), not the Windows box. Only
`09_profiling_hud.png` was regenerated there; the other screenshots were left as rendered on Windows, because
Linux font rendering changes their pixels without changing the UI.

### Not verified (needs a phone)
- The 15-cycle stress run (`scripts/stress_test_adb.sh -n 15 -e both`). The emulator earlier started a run and logged
  real `PrayogMetrics` lines, but software rendering was too slow to finish cycles. `docs/BENCHMARKS.md` still says
  "No run recorded yet" for that block, on purpose.
- Real heap/RSS/thermal values, HUD over a live camera preview, and SLM tokens/s with a sideloaded model.

### Next: Part 7 (web sandbox)

## UI restyle — "poster" look (2026-12-18, between Parts 6 and 7)

Requested by the user from two reference images (flat saturated colour blocks, hand-lettered headlines, black line art).
Palette, type and mood only; no artwork was copied.

- `ui/LabTheme.kt`: each step is one colour block (`LabColors.mood`: Home tomato, Set up yellow, Predict pink,
  Observe teal, working lavender, Explain orange) with black ink text. Black on every block is ≥ 6:1, muted ink ≥ 4.5:1.
  Charts, replay, telemetry, the facts table and the HUD stay on dark ink panels so the three curve colours keep their
  contrast. Material scheme is now light: ink buttons, chips and switches.
- Headlines use Londrina Solid (SIL OFL 1.1, `res/font/`, licence in `docs/licenses/`); body stays system sans,
  numbers stay monospace. Phase titles are upper-case with the normal words as their content description.
- `ui/Doodles.kt`: original line-art characters (a grinning ping-pong ball, a swinging ID badge) on the home cards,
  hidden from screen readers.
- `ui/ThreeCurveArOverlay.kt`: the curve legend sits on an ink pill. `ui/SessionScreens.kt`: cards are ink-outlined
  tints, "Hear the Difference" is a paper sticker button. Behaviour unchanged.
- Gate: BUILD SUCCESSFUL, `:app` 87 tests, 0 failures; lint 0 errors (same 7 app warnings). All screenshots re-rendered
  (Linux, `-Pscreenshots`).

## Part 7 — `web-sandbox/` zero-login static web app ✅ (2026-12-18)

### What it does
Vite + React + TypeScript static site that runs the Predict → Observe → Explain loop on the repo's real fixtures, fully
offline. Predict: draw on a canvas or use the keep-fraction slider, plus the one-tap mass question. Observe: 60 FPS
playback (bounce real time, pendulum 2×) of three balls/bobs (you, nature, ideal) and the chart with the measured curve,
the prediction and the dashed ideal ghost; WebAudio `StereoPannerNode` sonification (left = prediction, right = nature).
Explain: grounded payload with the "Your Intuition vs. Nature" tag and a shame-free label, grounded facts, measurement
notes, exact residual JSON, full `PhysicsResult` JSON, and What-If pills (swap tile↔carpet or 28°↔10°, "no energy lost",
"equal steps" / "half each swing"). `#/benchmarks` renders `docs/BENCHMARKS.md` at build time. "Download Lab Card"
saves one self-contained HTML file (inline CSS + SVG, no scripts).

### New dataset: ping-pong on carpet
`fixtures/generate_fixtures.py` now also writes `bounce_pingpong_carpet.wav` and `bounce_pingpong_carpet_trajectory.json`
(e = 0.55, 4 impacts, duller 0.9–2.6 kHz partials, no echo, its own seed). The existing four fixtures are byte-identical
(same SHA-256). The Kotlin `AcousticBounceDetector` hears only the first carpet impact (0 false positives), so the
solver falls back to the camera track: e = 0.5511, g = 9.801. This is the "soft-carpet acoustics" limitation, now
measured, and the web app shows it as a measurement note.

### Parity with Kotlin
- `android/core-audio-dsp/src/test/kotlin/com/prayoglens/audio/GoldenExportTest.kt` (3 tests): runs the real detector on
  both WAVs and the real solvers, diagnoser and payload builder on 4 datasets + 1 abstention, 8–10 prediction cases each,
  and writes `web-sandbox/src/data/golden.json` and `acoustic_impacts.json` with `-PwriteGolden`. Without the flag it
  fails if the committed files are stale (numbers to 1e-9, strings exact). `core-audio-dsp/build.gradle.kts` passes
  `prayog.golden` / `prayog.golden.write`.
- TypeScript port in `web-sandbox/src/physics/` keeps the Kotlin operation order, `Math.fround` where Kotlin uses
  `Float`, Java's `toRadians`/`toDegrees` constants, and `formatFixed`, which reproduces Kotlin `String.format` rounding
  (HALF_UP on the shortest decimal: 1.005 → "1.01", where JS `toFixed` gives "1.00").
- Result: 52 parity tests pass; largest relative difference in any solver number 3.5e-16, curves and text identical.

### Files
- `web-sandbox/`: `package.json` (exact versions), `index.html`, `vite.config.ts` (relative base, build-only CSP plugin),
  `tsconfig.json`, `playwright.config.ts`, `README.md`.
- `src/physics/` (`numerics`, `bounce`, `pendulum`, `diagnoser`, `payload`, `format`, `index`), `src/sketch/sketchMath.ts`,
  `src/data/` (`datasets.ts`, `golden.json`, `acoustic_impacts.json`), `src/lab/` (`analysis.ts`, `labCard.ts`),
  `src/ui/` (`PredictPanel`, `ObservePanel`, `ExplainPanel`, `draw`, `sonifier`, `theme`), `src/benchmarks/`
  (`markdown.ts`, `BenchmarksPage.tsx`), `src/App.tsx`, `src/main.tsx`, `src/styles.css`. `src/contracts.ts` unchanged.
- Tests: `tests/parity.test.ts`, `format.test.ts`, `sketchMath.test.ts`, `labCard.test.ts`, `markdown.test.ts`;
  `e2e/sandbox.spec.ts`.
- Repo: `fixtures/generate_fixtures.py`, `fixtures/MANIFEST.json`, two new carpet fixtures (also shipped as app assets),
  `docs/BENCHMARKS.md` (carpet acoustics, web sandbox block, test counts).

### Test metrics
- `npm run typecheck`: 0 errors. `npm run test`: 5 files, 82 tests passed. `npm run build`: 355 KB JS (109 KB gzip), 6 KB CSS.
- `npx playwright test` (Chromium 1.63 + axe 4.14, tags wcag2a/aa/aaa, wcag21a/aa/aaa, best-practice): 7 passed.
  0 console errors, 0 axe violations, no horizontal overflow at 320 px and 1440 px, all three steps above the fold at
  1440 × 900, no request leaves the site, and the lab works with the network cut after the first load.
- Lab Card: 12.2 KB (bounce), 11.2 KB (pendulum).
- Gradle gate (`:core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug`):
  BUILD SUCCESSFUL, 296 test cases, 0 failures (`:core-audio-dsp` 38, others unchanged). Lint 0 errors (same warnings
  as Part 6). Debug APK 97.3 MB (carpet fixtures added as Demo Replay assets).

### Not done here
- No public deployment yet: `dist/` is ready for GitHub Pages / Cloudflare Pages / Vercel, but publishing needs the
  owner's account.

## Part 8 — final audit and submission package ✅ (2026-12-18)

### Audit
`/judge-audit` over the repo; the full P0/P1 list is in `docs/AUDIT.md`. P0s fixed:
1. Root `README.md` was missing. Added: hook line, sandbox and APK status, mermaid diagram of the two-phase memory
   handoff, benchmark table copied verbatim from `docs/BENCHMARKS.md`, limitations (sunlight glare, soft-carpet
   acoustics, offline Hindi pack, abstention, large angles, unverified hardware), AI/model transparency, build steps.
2. Denied camera/microphone on the home screen left the student with no message. `permissionOutcomeNote()` in
   `ui/SessionScreens.kt` now names what is off and points to Demo Replay Mode or Settings.
3. Stale test counts in `docs/BENCHMARKS.md` updated.

### README claim check
Every number in the README appears in `docs/BENCHMARKS.md` with its source test; every component it names exists
(`PhaseHandoffCoordinator`, `PhaseHandoffTest`, `GuardedCoachTest`, `NumericHallucinationGuardrail`, `ModelLocator`
sideload path, `litertlm-android` 0.19.1, LiteRT 1.4.2, merged manifest without `INTERNET`). Things that do not exist
yet (public sandbox URL, release APK, bundled models, phone measurements) are stated as such.

### Files
`README.md` (new), `docs/AUDIT.md` (new), `docs/BENCHMARKS.md`, `docs/PROGRESS.md`, `HANDOFF.md`,
`android/app/src/main/java/com/prayoglens/predict/ui/SessionScreens.kt`,
`android/app/src/test/kotlin/com/prayoglens/predict/PermissionNoteTest.kt` (new, 3 tests).

### Test metrics
- Gradle gate: BUILD SUCCESSFUL, 299 test cases, 0 failures (`:core-physics` 58, `:core-audio-dsp` 38,
  `:core-vision` 34 × 2, `:core-slm` 45, `:app` 90). Lint 0 errors.
- Web sandbox: typecheck clean, Vitest 82 passed, Playwright + axe 7 passed.

### Still open (needs the owner or a phone)
Public deploy of `web-sandbox/dist`, a published release APK, and the phone-only measurements listed in `docs/AUDIT.md`.

## Mentor follow-up — low-RAM phones, landscape and tablets ✅ (2026-12-19)

### Low-RAM phones (2–3 GB)
- minSdk was and stays 26 (Android 8.0). The thermal check already degrades on API < 29.
- `core-slm/.../SlmMemoryPolicy.kt` (new): pure policy. `atStartup()` skips the model on Android Go builds, total RAM
  under 3.3 GiB (3 GB phones report ~2.7–2.9 GiB, 4 GB phones ~3.6–3.8 GiB), system low-memory, or free memory below
  model file + 768 MiB. `beforeLoad()` / `gate()` re-check free memory right before the model loads.
- `FallbackReason.LOW_MEMORY` (badge: "this phone's memory is kept for the measurements"); `GuardedCoach` takes a
  `MemoryGate` (consulted only while the model is unloaded) and a `noModelReason`.
- `app/.../handoff/AndroidMemoryProbe.kt` (new): `ActivityManager.getMemoryInfo()` + `isLowRamDevice()`.
- `SessionViewModel`: decides once at startup (logged under `PrayogCoach`); a skipped model is never constructed.

### Landscape and tablets
- `app/.../ui/AdaptiveLayout.kt` (new): `LabLayout` (two panes when ≥ 600 dp and landscape, or ≥ 840 dp; single
  column capped at 640 dp otherwise), `ReadableColumn`, `AdaptivePanes`, `orientationFor()`.
- `SessionScreens.kt`: Home/Calibrate use the capped column; Predict, Observe (Demo Replay) and Explain put the
  canvas/replay/graph in a left pane at its 1.1:1 shape and scroll the controls on the right.
- `AndroidManifest.xml`: the fixed `screenOrientation="portrait"` is gone. Live camera steps request portrait at
  runtime (the IMU horizon maths assumes device axes = screen axes); Home, Demo Replay and Explain follow the device.
  `configChanges` keeps the activity (and an in-progress drawing) across rotation.

### Tests
- `core-slm` `SlmMemoryPolicyTest` (10): 2/3/4/8 GB phones, Android Go, low memory, exact thresholds, gate, GuardedCoach wiring.
- `app` `LowRamStartupTest` (4, Robolectric `ShadowActivityManager`), `AdaptiveLayoutTest` (9: pure rules plus laid-out
  geometry at 400×860, 860×400, 800×1280 and 1280×800 dp).
- Screenshots (Robolectric, `-Pscreenshots`): `docs/screenshots/10_tablet_landscape_explain.png`,
  `11_tablet_landscape_predict.png`, `12_tablet_portrait_explain.png`, `13_phone_landscape_explain.png`.

- Gradle gate (`:core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug`):
  BUILD SUCCESSFUL, 322 test cases, 0 failures (`:core-physics` 58, `:core-audio-dsp` 38, `:core-vision` 34 × 2,
  `:core-slm` 55, `:app` 103). Lint 0 errors. Debug APK 97.0 MB.

### Not verified
- No physical 2–3 GB phone or tablet was used; thresholds come from typical `totalMem` readings.
- Android 16 with targetSdk 36 ignores orientation requests on large screens; the app targets 35 today, so the
  portrait request for live camera steps still applies. Moving to targetSdk 36 needs the camera/IMU maths to handle
  landscape.

## Round 2 links — public web sandbox and release APK (2026-12-19)

- Web sandbox deployed from `main` (9621b79) to **https://prayoglens-predict.vercel.app/** (Vercel, Git-connected:
  root `web-sandbox/`, `npm ci && npm run build`, output `dist/`). Checked as an anonymous visitor: page returns 200,
  and a full Predict → Observe → Explain run works for Ball bounce (tile: e = 0.78, g = 9.83 m/s²) and Pendulum
  (28°: measured period 1.76 s vs textbook 1.74 s).
- Release APK built from `main` with `:app:assembleRelease` (Linux JDK 21, SDK platform 35), zipaligned and signed
  with apksigner (v2/v3 scheme): `PrayogLens-Predict-v0.1.0.apk`, versionName 0.1.0, minSdk 26, 92.5 MB,
  SHA-256 `bbc5566dfb8785576cb295f99163cc3dc583c639fa1d6e041f77230857e29132`. The signing key is kept outside the
  repository. The README links point at GitHub Release `v0.1.0`, which the owner publishes with this APK
  attached (this session cannot create releases).
- Files changed: `README.md` (Try it section with both links, what works / what doesn't yet), `docs/PROGRESS.md`.
- No code changed, so no tests were re-run for this entry.

## Round 2 feature — Scan a question ✅ (2026-12-19)

A student photographs (or types) a textbook ball-bounce or pendulum problem and gets a labelled diagram, an animated
simulation, the worked answer, and the "Intuition vs. Nature" explanation. Everything stays offline.

### How it works
1. **Read.** Android: system camera (`TakePicture` into `cache/scans/`) or the photo picker, then bundled ML Kit Latin
   text recognition (`com.google.mlkit:text-recognition:16.0.1`, model inside the APK). The OCR reader is closed
   before the coach runs, so vision and the SLM never hold memory together. ML Kit's transport library declares
   `INTERNET`/`ACCESS_NETWORK_STATE`; both are removed with `tools:node="remove"` and a Robolectric test checks the
   merged manifest. Web: a typed-question box (`#/question`).
2. **Parse** (`QuestionParser`, deterministic): fixes common OCR slips (O→0, l→1, decimal commas), refuses topics
   outside the two experiments (projectiles, circuits, …), picks bounce or pendulum by keywords, and extracts h₀, h₁, e,
   n, L, θ₀, T, γ, t, m and g with the source text for each value. Confidence = OCR confidence × parse score; below 0.6
   the student is asked to check the values first.
3. **Solve** (`TextbookSolver`): matched problem types give the closed-form answer with worked steps; partial
   questions fall back to the tutor path, which shows only what the given values imply and never invents an answer.
4. **Cross-check.** Every bounce answer is replayed as a synthetic recording through `BouncePhysicsSolver`, and every
   pendulum answer as an RK4 swing through `PendulumPhysicsSolver`. They must agree within 2%.
5. **Coach.** The payload's facts come only from solver numbers. The grounded template is the default. The on-device
   model is used only if the device allows it, and any number it says is checked by `NumericHallucinationGuardrail`
   (±2%) before it is shown or spoken.
6. **Honest fallbacks.** Unsupported topics, unreadable photos, missing values and low OCR confidence each get a plain
   message. The student can edit every value, the experiment and the goals, or type the question instead.

### Files
- Shared corpus: `fixtures/textbook_questions.json` (17 questions; read by both the Kotlin and the TypeScript tests).
- `:core-physics`: `com/prayoglens/textbook/` `TextbookModel.kt`, `QuestionParser.kt`, `TextbookKinematics.kt`,
  `TextbookSolver.kt`. Tests: `TextbookCorpus.kt`, `QuestionParserTest.kt`, `TextbookSolverTest.kt`.
- `:core-slm` test: `ScannedQuestionCoachTest.kt`.
- `:app`: `scan/ScanController.kt`, `scan/MlKitQuestionReader.kt`, `ui/ScanScreens.kt`, `ui/ScanSimulation.kt`,
  `session/SessionViewModel.kt`, `ui/SessionScreens.kt` (home-screen entry card), `AndroidManifest.xml`,
  `res/xml/file_paths.xml`, `build.gradle.kts`, `gradle/libs.versions.toml`. Tests: `ScanControllerTest.kt`,
  `ScanScreenTest.kt`, `ScanScreenshotTest.kt`, `ScanTestSupport.kt`.
- Screenshots: `docs/screenshots/20_scan_start.png` … `24_scan_unsupported.png`, `web_question_bounce.png`,
  `web_question_pendulum.png`.
- Web sandbox: `src/textbook/textbook.ts` (TypeScript port), `src/ui/QuestionPanel.tsx`, `src/App.tsx` (new route and nav
  link), `src/styles.css`, `tests/textbook.test.ts`, `e2e/sandbox.spec.ts`.

### Test metrics
- Gradle gate (`:core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug
  assembleDebug`): BUILD SUCCESSFUL, 363 test cases, 0 failures (`:core-physics` 106, `:core-audio-dsp` 38,
  `:core-vision` 34 × 2, `:core-slm` 47, `:app` 104). Lint 0 errors (warnings unchanged from Part 8).
- The debug APK is 140.5 MB, up from 97.3 MB. The bundled OCR model and its native libraries for four ABIs make up most
  of the increase. An arm64-only release split would remove most of it.
- Web sandbox:
  - typecheck clean.
  - Vitest: 6 files, 117 tests passed. 35 of them are the shared-corpus parity tests.
  - Build: 401 KB JS (126 KB gzip).
  - Playwright + axe: 9 passed. 0 axe violations and no horizontal overflow at 390 px and 1280 px.

### Not verified
- No real-phone OCR run yet. ML Kit has only been checked in the build: it is bundled and the manifest has no
  INTERNET permission. The camera intent and recognition on real textbook photos still need a phone.
- Recognition accuracy on handwriting, and on printed text that is curved or in low light, has not been measured.

## Production-readiness pass ✅ (2026-12-19, stacked on PR #7)

Goal: turn the web sandbox from separate pages into one product, and apply the equivalent audit to the Android app.

### Web sandbox (v0.8.0)
- **App shell**: sticky header with the brand, an active-route nav (bottom tab bar under 640 px), one `--page-max` and
  `--content-max`, route transitions without reloads. Each route sets the title, scrolls to the top and moves focus.
- **Routing**: `src/lib/router.ts` with a real "Page not found" view; `public/404.html` for unknown paths on the host.
- **Design tokens**: `src/tokens.css` (colour, space, radius, type, elevation, motion, z-index); `styles.css` only composes them.
- **Persistence**: `src/lib/storage.ts` (versioned, validated, never throws). Lab choices and the finished run, the sound
  setting, and the question text and edits survive refresh and tab switches. "Start over" clears it.
- **First run and feedback**: Explain card empty state with a CTA, skeleton while a run plays, toasts, error boundary,
  inline number validation, Clear button, shortcuts dialog (`?`, `R`, `1 2 3`, `Esc`).
- **Install**: web manifest, icons (any and maskable), apple-touch icon, theme colour, build-time service worker that
  precaches every built file. Still no runtime network calls.
- **Cleanup**: removed the unused `playwright-core` devDependency, template boilerplate in `index.html`, README updated.

### Android
- `UserPrefs` (`session/UserPrefs.kt`) saves the coach language, demo-vs-live mode and experiment in app-private
  SharedPreferences and restores them on start. No new permission or dependency. `UserPrefsTest` covers fresh install,
  round trip and corrupt values.
- Audit found no TODO/FIXME, no empty click handlers and no placeholder data in `app/src/main`.

### Files
`web-sandbox/`: `index.html`, `vite.config.ts`, `sw.template.js`, `public/*`, `src/tokens.css`, `src/styles.css`,
`src/App.tsx`, `src/main.tsx`, `src/sw-register.ts`, `src/lib/{router,storage}.ts`, `src/lab/{session,useLab}.ts`,
`src/ui/{Dialog,Toast,ErrorBoundary,NotFound}.tsx`, panels, `e2e/sandbox.spec.ts`, `README.md`.
`android/app`: `session/UserPrefs.kt`, `session/SessionViewModel.kt`, `UserPrefsTest.kt`.

### Test metrics
- Web: typecheck clean; Vitest 6 files, 117 passed; build 413 KB JS (130 KB gzip); Playwright + axe (AAA tags) 15 passed
  (9 existing, 6 new: persistence, question persistence, 404, shortcuts dialog, installability, first run).
- Android gate (`:core-physics:test testDebugUnitTest lintDebug assembleDebug`): BUILD SUCCESSFUL. Result files show 332
  test cases, 0 failures, 0 errors (23 tasks came from the Gradle cache), lint 0 errors.

### Not verified
- Install prompt and offline launch on a real phone, and the service worker update path on a second deploy.
- The Android preference restore on a real device (only the logic is unit-tested).
- Hover and animation feel was checked in headless Chromium screenshots only.


## Part 9 addendum: NCERT scan-a-question with VLM tiering and animated explanation (2026-12-19)

Branch: PR 8 work. Goal: read a photographed NCERT Class 9-12 question offline, solve it with the deterministic solver,
and play a synced animated explanation. INTERNET stays out of the manifest (checked in the merged debug manifest).

### What changed
- **Contracts and solver** (`:core-physics`, `com.prayoglens.ncert`): `QuestionSolveRequest`, `ExtractedProblemSpec`,
  `VerifiedSolution`, `AnimationSceneSpec`; `VlmJsonParser`; `NcertSolver` (9 topics, every one self-checked);
  `NcertScenes`; `NcertSolverBridge` (abstain < 0.5, 2% disagreement, solver wins); `NcertTextExtractor` (rule reader).
- **Readers** (`:core-slm`): `VisionQuestionEngine`, `LiteRtVlmEngine`, `CompactLlmQuestionEngine`,
  `RulesQuestionEngine`, `QuestionReaderChain` (falls through tiers, closes each engine), `ReaderTierPolicy` (RAM
  tiers), `NcertExplainer` + `NcertSceneAudit` (guardrail on explanation, captions, labels). `NumericHallucinationGuardrail`
  gained an overload that takes facts plus grounded text; `ModelLocator` ignores `vlm` files.
- **App**: `scan/NcertPipeline`, `scan/ScanImageEncoder`, `ScanController` (new UNDERSTANDING stage, routing),
  `ui/anim/{AnimationPlayerState,QuestionAnimationPlayer}`, `ui/NcertScanContent`, `handoff/PhaseHandoffCoordinator`
  (`ScanPhaseGate`), `metrics/{ScanMetrics,HackMetrics,HackMetricsMonitor,AndroidDeviceProbe}`, `ui/HackTrackerHud`
  (3 rows that appear only after a scan), `session/SessionViewModel`.
- **Web** (`web-sandbox`): `src/ncert/{types,scene,solver,extract,bridge}.ts`, `src/ui/{NcertPanel,QuestionPanel}.tsx`,
  `src/data/ncert_golden.json` (written by `NcertGoldenExportTest -PwriteGolden`), tests `ncert.test.ts`,
  `ncertParity.test.ts`, e2e `NCERT question ...`.
- **Fixtures**: `fixtures/generate_ncert_fixtures.py`, `fixtures/ncert_questions.json`.
- **Docs**: README ("Scan a question", tier table, how to swap VLM weights), `docs/BENCHMARKS.md`.

### Test metrics
- `:core-physics:test` 238 tests, 0 failed (180 NCERT incl. the golden check). `:core-slm:testDebugUnitTest` 105, 0 failed.
  `:app:testDebugUnitTest` 119 cases, 0 failed (the 3 Robolectric classes needed the Maven mirror for their runtime jar;
  re-run and green). `lintDebug` and `assembleDebug` succeeded. Merged manifest has no INTERNET.
- Web: typecheck clean; Vitest 8 files, 356 passed; build ok; Playwright + axe 17 passed (2 new).

### Not verified
- No VLM or OCR was run on a phone, and no model file exists in this environment: `LiteRtVlmEngine` and the real ML Kit
  path are compiled and unit-tested with scripted readers only.
- Animation frame pacing, RAM with a model loaded, and the airplane-mode profile need a real phone (steps in BENCHMARKS).
- Nothing was installed on the user's phone.
