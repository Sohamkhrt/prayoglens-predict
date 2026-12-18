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

### Next: Part 2 (`:core-audio-dsp` impact detector + curve sonifier)

