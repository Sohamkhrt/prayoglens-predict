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

### Next: Part 1 (`:core-physics` solvers + MisconceptionDiagnoser, 30+ tests)

### Part 0 exit gate (verified 2026-12-18)
- `./gradlew tasks`: BUILD SUCCESSFUL, exit 0 (JDK 21 daemon).
- `./gradlew :core-physics:test :app:assembleDebug testDebugUnitTest`: BUILD SUCCESSFUL. ContractsTest 3/3 passed; `app-debug.apk` built, so every catalog dependency resolves.

