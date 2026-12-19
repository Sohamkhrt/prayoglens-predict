# PrayogLens Predict

**Guess how a ball bounces or a pendulum swings, watch nature do it, and have an offline tutor explain the gap using
only numbers the physics actually measured.**

An offline-first Predict → Observe → Explain (POE) physics lab for Android, with a zero-login web sandbox. Two
experiments only: a 40 mm ping-pong ball bouncing (restitution) and an ID-badge lanyard pendulum (damped SHM).

## Try it

- **In a browser, nothing to install:** https://prayoglens-predict.vercel.app/ — pick Ball bounce or Pendulum, draw
  or slide your prediction, press **Run the experiment**, and read the Explain card.
- **On an Android phone:** install the
  [v0.1.0 APK](https://github.com/Sohamkhrt/prayoglens-predict/releases/download/v0.1.0/PrayogLens-Predict-v0.1.0.apk)
  (allow "install unknown apps" when asked), then turn on **Demo Replay Mode** on the home screen to run both
  experiments from recorded data with no ball, camera or microphone.

**What works now**

- Predict → Observe → Explain for both experiments, from recorded runs (web and app) or live camera + microphone (app).
- Every number (g, restitution, energy loss, damping, period) comes from the deterministic solver, never from AI.
- The tutor is the grounded template coach by default, in English and Hindi, and works fully offline.

**What doesn't yet**

- No language model ships with the app. A quantized Qwen2.5-1.5B-Instruct `.litertlm` file is an optional sideload
  (see [AI and model transparency](#ai-and-model-transparency)); without it the template coach answers.
- No vision model ships; live tracking uses the colour-and-shape CPU tracker.
- Live camera steps run in portrait (phone upright) only.
- Phone measurements (model speed, memory per phase, the 15-cycle stress run) are not recorded yet.

| | |
| --- | --- |
| Web sandbox (no install) | **https://prayoglens-predict.vercel.app/** (works on a phone or laptop browser; source in [`web-sandbox/`](web-sandbox/)) |
| Android APK | **[PrayogLens-Predict-v0.1.0.apk](https://github.com/Sohamkhrt/prayoglens-predict/releases/download/v0.1.0/PrayogLens-Predict-v0.1.0.apk)** ([release page](https://github.com/Sohamkhrt/prayoglens-predict/releases/tag/v0.1.0); Android 8.0+, signed release build) |
| Progress log | [`docs/PROGRESS.md`](docs/PROGRESS.md) (every Part: files, tests, what is not verified) |
| Measured numbers | [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md) |
| Data contracts | [`docs/CONTRACTS.md`](docs/CONTRACTS.md) |

![Web sandbox at 1440 px: Predict, Observe and Explain side by side](docs/screenshots/web_sandbox_1440.png)

## How a run works

1. **Predict.** The student draws the curve they expect (or sets "each bounce keeps X%" on a slider) and answers one
   tap: "if it were twice as heavy, would it fall faster?"
2. **Observe.** The phone films the motion and listens. Bounce timing comes from the microphone
   (`:core-audio-dsp`), position from the camera (`:core-vision`), calibrated in-plane from the 40 mm ball or the
   85.6 × 54 mm ID badge. The measured curve, the prediction and the textbook ideal are overlaid, and the curves can be
   heard in stereo (left = prediction, right = nature).
3. **Explain.** `:core-physics` computes g, restitution e, energy loss, damping γ and period deterministically. A
   diagnoser names the gap ("equal-steps expectation", "no-loss expectation", "wide-swing effect", …) and builds a
   grounded, shame-free Socratic payload. A small on-device language model may paraphrase it; every number it says is
   checked against the solver output (±2%) before text-to-speech, and on any mismatch the template text is used instead.

### Scan a question (NCERT Class 9-12 and the two lab experiments)

Photograph a textbook question, or type it in the web sandbox under **Solve a question**. A *reader* turns the photo
or text into a small structured spec (topic, given numbers in SI, what is asked, a confidence). Nothing the reader
says is ever shown as an answer. The deterministic solver computes every number, checks it a second way, and a scene
player draws and narrates it.

- **Topics:** kinematics (SUVAT), free fall, projectiles, simple pendulum / SHM, work-energy-power, uniform circular
  motion, mirrors and lenses, vector addition, plus the original ball-bounce and damped-pendulum lab questions.
- **Readers, best first:** a multimodal on-device VLM (LiteRT-LM), OCR plus a compact on-device LLM, OCR plus the rule
  reader. The phone picks the best one that fits its RAM (table below); every tier falls back to the next one.
- **Solver bridge:** abstains below 0.5 confidence with a "retake the photo or crop the equation" prompt; numbers a VLM
  claimed that differ from the solver by more than 2% are logged (`HackMetrics`, "Reader vs solver") and replaced by the
  solver's value; if the solver's own independent check fails, no number is shown.
- **Explanation:** a template always works. A model may paraphrase it, but every number must pass
  `NumericHallucinationGuardrail` (±2%) against the solution, or the template is used. Scene captions and labels are
  audited the same way.
- **Animation:** a deterministic 2D scene (121 keyframes, force/velocity arrows, trajectory trail, step captions),
  played by a Compose Canvas player on the phone (`withFrameNanos`: play/pause, scrub, 0.5×/1×, voice on/off) and by a
  canvas player in the web sandbox. No video or diffusion model. The two platforms produce the same scene: a Kotlin
  test writes `web-sandbox/src/data/ncert_golden.json` and the TypeScript port must reproduce it.
- **Memory:** the reader model is loaded and closed before the animation starts, and vision is released first
  (`PhaseHandoffCoordinator.beforeReaderModelLoad` / `afterReaderModelClosed` / `animationStarts`).

| Phone RAM | Reader used | Notes |
| --- | --- | --- |
| under 3.5 GB (or low-memory flag) | OCR + rules | No model is ever loaded. |
| 3.5 to 5.8 GB | OCR + compact LLM if one is installed and fits, else rules | |
| 5.8 GB and up | VLM if installed and it fits, else compact LLM, else rules | |

A model "fits" when `file size × 1.3 + 300 MB` is below the free RAM minus a 700 MB reserve. These are conservative
estimates, not measurements.

#### How to swap NCERT VLM weights

No model ships in the app or the repository. To try one:

1. Get a multimodal `.litertlm` model you are licensed to use (a small Gemma-3n-class or other LiteRT-LM vision
   model) and put `vlm` in the file name, for example `ncert-vlm-q4.litertlm`. A text-only `.litertlm` without `vlm` in
   the name is used as the compact reader.
2. `adb push ncert-vlm-q4.litertlm /sdcard/Android/data/com.prayoglens.predict/files/models/`. Files under 50 MB are ignored.
3. Open **Scan a question**. The HUD row "Scan reader" shows which tier ran and why. To remove it, delete the file.
4. The reader must answer with the JSON in `NcertPrompts` (topic, givens, unknowns, confidence). Unknown topics or
   symbols are dropped with a warning and a low confidence leads to the retake prompt, so a weaker model costs
   accuracy of *reading*, never accuracy of the answer.

`LiteRtVlmEngine` is written against the LiteRT-LM 0.19.1 API (`Contents.of(ImageBytes, Text)`) and compiles, but
**has not been run against a real model** (none exists in this build environment). Treat the VLM tier as untested on
hardware until the device steps in `docs/BENCHMARKS.md` are done.

## Architecture: two-phase memory handoff

Vision and the language model never hold memory at the same time. The session state machine is
`IDLE → CALIBRATING → PREDICTING → CAPTURING → RELEASING_VISION → REASONING_SLM → COACHING`.

```mermaid
flowchart LR
    subgraph A["Phase A: perception (camera + mic)"]
        CAM["CameraX analyzer<br/>delegate cascade NPU → GPU → XNNPACK → HSV+Kalman CPU"]
        MIC["AudioRecord<br/>AcousticBounceDetector (Δt timing)"]
        CAM --> REC["CaptureRecording<br/>track + impacts"]
        MIC --> REC
    end
    REC --> PHYS["core-physics<br/>BouncePhysicsSolver / PendulumPhysicsSolver<br/>→ PhysicsResult JSON (the only numeric truth)"]
    PHYS --> DIAG["MisconceptionDiagnoser<br/>+ SocraticPayloadBuilder<br/>→ grounded facts"]
    DIAG --> REL["RELEASING_VISION<br/>unbind CameraX, close interpreters,<br/>log Phase A RSS"]
    subgraph B["Phase B: reasoning (no camera in memory)"]
        SLM["SlmEngine.load()<br/>LiteRT-LM .litertlm (optional)"]
        GUARD["NumericHallucinationGuardrail<br/>every number ±2% of a fact"]
        TPL["Grounded template coach<br/>(instant fallback)"]
        SLM --> GUARD
        GUARD -- "mismatch / no model / thermal" --> TPL
    end
    REL --> SLM
    GUARD -- "verified" --> TTS["Offline TTS / on-screen coach<br/>EN / हि"]
    TPL --> TTS
```

`PhaseHandoffCoordinator` enforces the order (vision closed before `SlmEngine.load()`), and
`PhaseHandoffTest` in `:app` checks it. Modules: `:core-physics` (pure JVM, contracts + solvers), `:core-audio-dsp`,
`:core-vision`, `:core-slm`, `:app` (Compose).

## Verified benchmarks

Every row below is copied from [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md), which says which test or script measured
it. All of these were measured on a JVM or in Chromium against the deterministic fixtures in `fixtures/`; none were
measured on a phone yet.

| Quantity | Truth | Measured | Error |
| --- | --- | --- | --- |
| e, audio only | 0.78 | 0.7800 | < 0.001% |
| e, vision only | 0.78 | 0.7800 | < 0.01% |
| g, bounce (fused) | 9.81 | 9.832 | +0.22% |
| g, pendulum 28° | 9.81 | 9.809 | −0.01% |
| g, pendulum 10° | 9.81 | 9.811 | +0.01% |
| damping γ, 28° / 10° | 0.040 | 0.0398 / 0.0394 | −0.4% / −1.6% |
| release angle | 28° / 10° | 28.02° / 10.02° | 0.02° |

- Acoustic timing on tile: 5 of 5 impacts detected, 0 false positives, Δt error ≤ 0.040 ms (budget 8 ms).
- Soft carpet: 1 of 4 impacts heard, 0 false positives; the camera fallback still gives e = 0.5511 (truth 0.55).
- Grounded template coach: < 10 ms (asserted in `GuardedCoachTest`). Guardrail: 34 tests.
- Web sandbox: the TypeScript port matches the Kotlin solvers (worst relative difference 3.5e-16 over 52 parity
  checks); 0 console errors and 0 WCAG 2.1 A/AA/AAA axe violations at 320 px and 1440 px.
- Tests: `:core-physics` 58, `:core-audio-dsp` 38, `:core-vision` 34 × 2, `:core-slm` 45, `:app` 90, web Vitest 82,
  web Playwright 7.
- **Not measured yet:** on-device model speed (tokens/s, load time), Phase A/B memory on a phone, and the 15-cycle
  stress run (`scripts/stress_test_adb.sh`; its block in `docs/BENCHMARKS.md` says "No run recorded yet").

## Limitations and guardrails

- **Sunlight glare.** No vision model ships yet (`assets/models/ball_badge_int8.tflite` is specified but absent), so
  live runs use the colour-and-shape CPU fallback (`CV_FALLBACK`). It looks for an orange or white ball and a white
  badge; strong sunlight or glare that washes those colours out can lose the track. Not tested outdoors.
- **Soft-carpet acoustics.** Carpet muffles bounce sounds. On the carpet fixture the detector hears only the first of
  four impacts, so timing-based restitution is unavailable and the solver uses the camera arcs instead (it says so on
  screen). With no calibrated camera track as well, the solver abstains rather than guessing.
- **Offline Hindi pack.** Hindi speech uses Android's own offline `SpeechRecognizer` and `TextToSpeech`. The Hindi
  language pack must be installed on the phone beforehand; without it voice falls back to on-screen text and typed
  answers. English and Hindi templates both pass the numeric guardrail in tests; neither voice path is verified on a phone.
- **Abstention.** When the fit is poor (confidence < 0.5) the solver returns no numbers and the coach says so, with no
  digits in its text.
- **Large angles.** Above 15° the small-angle formula 2π√(L/g) is flagged rather than trusted (28° run: 1.1% longer).
- **Low-RAM phones (2–3 GB).** Android 8.0 (API 26) and newer are supported. At startup the app reads
  `ActivityManager` memory info; on Android Go builds, phones reporting under 3.3 GiB of RAM, or when free memory is
  below the model file size + 768 MiB, the language model is never loaded and the grounded template coach answers
  (badge: "this phone's memory is kept for the measurements"). Free memory is checked again right before the model
  loads. The thresholds are set from typical RAM readings, not measured on a 2–3 GB phone yet.
- **Landscape and tablets.** Home, Demo Replay and the Explain screen rotate; on wide windows (≥ 600 dp landscape,
  or ≥ 840 dp) the graph sits beside the coach, and on tablets in portrait the column is capped at 640 dp. Live
  camera steps stay portrait because the tilt and camera maths assume it. Checked with Robolectric layout tests and
  screenshots at 860 × 400, 800 × 1280 and 1280 × 800 dp, not on a physical tablet.
- **Unverified on hardware.** Camera binding, real frame rates, the NPU/GPU/XNNPACK delegates and the model runtime
  compile against the real APIs and are covered by JVM tests with synthetic frames, but have not run on a phone.

## AI and model transparency

- **Numbers never come from AI.** g, e, energy loss, damping, period, release angle and every residual are computed
  by deterministic least-squares code in `:core-physics` (and its TypeScript port in the web sandbox).
- **Language model (optional, not shipped).** `:core-slm` can run a user-sideloaded, quantized
  Qwen2.5-1.5B-Instruct `.litertlm` file through Google LiteRT-LM (`litertlm-android` 0.19.1), on-device only. Put it
  in `/Android/data/<package>/files/models/`. No model is bundled with the app or the repository; without one, the
  grounded template coach is used. Its only input is the grounded `SocraticPromptPayload`, and every numeric token it
  produces must match a grounded fact within ±2% (`NumericHallucinationGuardrail`) or the template is shown instead.
- **Vision model (optional, not shipped).** `:core-vision` can load an int8 `.tflite` detector through LiteRT 1.4.2
  with NPU → GPU → XNNPACK delegates; today the model-free HSV + Kalman tracker does the work.
- **Speech.** Android's built-in offline speech recognition and text-to-speech; no cloud speech service.
- **Web sandbox.** Runs no model at all; the coach text is the grounded template.
- **Network.** The Android app declares no `INTERNET` permission (its runtime permissions are only `CAMERA` and
  `RECORD_AUDIO`), so it cannot send data anywhere. The web sandbox makes no requests after loading and ships a `default-src 'self'` Content-Security-Policy.
- **How this was built.** Much of the code and documentation was written with the help of Claude Code (Anthropic),
  following the rules in [`CLAUDE.md`](CLAUDE.md).

## Build

Android (JDK 21, Android SDK platform 35):

```bash
cd android
./gradlew :core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug
# APK: android/app/build/outputs/apk/debug/app-debug.apk
```

`android/gradle.properties` pins `org.gradle.java.home` to the Windows Android Studio JBR used to develop this. On
another machine, override it: `./gradlew -Dorg.gradle.java.home=/path/to/jdk-21 …`.

Web sandbox (Node ≥ 20.19):

```bash
cd web-sandbox
npm ci && npm run typecheck && npm run test && npm run e2e
```

Fixtures: `python fixtures/generate_fixtures.py` (numpy, fixed seed) regenerates `fixtures/`.

Demo without a ball: turn on **Demo Replay Mode** on the home screen; it replays the recorded fixtures through the
same pipeline, with no camera or microphone needed.
