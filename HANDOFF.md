# PrayogLens Predict — Handoff (continue on another machine)

Repo: https://github.com/Sohamkhrt/prayoglens-predict (private). Read `CLAUDE.md`, `docs/CONTRACTS.md`, `docs/PROGRESS.md` first.
Offline-first Predict-Observe-Explain AR physics lab (Ball Bounce / Damped Pendulum) with a Socratic voice coach.

## Status

| Part | What | State |
| --- | --- | --- |
| 0–1 | Scaffold, contracts, fixtures | Done, pushed |
| 2 / 2b | `:core-physics` solvers, `:core-audio-dsp` | Done, pushed |
| 3 | `:app` session state machine + UI, Demo Replay | Done, pushed |
| 4 / 4b | `:core-vision` delegate cascade, live camera wiring | Done, pushed |
| 5 | `:core-slm` coach, numeric guardrail, voice, PDF report, phase handoff | Done, pushed (`414e8c8`), gate green, 240 tests |
| **6** | **HackTracker HUD + PrayogMetrics logcat + `scripts/stress_test_adb.sh`** | **Code written; see "Part 6 state" below** |
| 7 | `web-sandbox/` (Vite + React + TS, solver port, Playwright + axe) | Not started |
| 8 | `/judge-audit`, README, submission package | Not started |

### Part 6 state (what exists, what is unverified)
Written: `app/.../metrics/` (HackMetrics, HackMetricsMonitor, AndroidDeviceProbe), `ui/HackTrackerHud.kt`,
`stress/StressRunner.kt`, debug-only launch extras in `MainActivity`, `scripts/stress_test_adb.sh`, `docs/BENCHMARKS.md`,
new tests `HackMetricsTest`, `StressRunnerTest`, `HackTrackerHudTest`, plus a `09_profiling_hud` screenshot case.

Verified (JVM): `:app:compileDebugKotlin` clean; the 17 new Part 6 tests pass (HackMetricsTest 10, StressRunnerTest 4 incl.
"every transition reaches the phase callback", HackTrackerHudTest 3 incl. 48dp toggle and touches passing through the panel).
**Not re-run since these edits:** the full gate (all other modules' tests, `lintDebug`, `assembleDebug` — the 17 new tests are
not yet counted in the 240 from Part 5), and the `-Pscreenshots` render of `09_profiling_hud`. Run the gate first and fix anything red.
Phase logging now comes from `SessionController.onPhaseChanged` because a `StateFlow` conflated fast transitions.

Emulator finding: the stress run started and logged real `PrayogMetrics` lines (rss, heap, offline badge, demo acoustic
Δt 0.5 ms), but the software-rendered x86 emulator was too slow to finish cycles. Use a real phone for the 15-cycle run.
No benchmark numbers are recorded in `docs/BENCHMARKS.md` yet; the stress block there says so.

Part 6 TODO to close it: (1) run the gate, (2) `./gradlew :app:testDebugUnitTest -Pscreenshots` and look at
`docs/screenshots/09_profiling_hud.png` (HUD must not cover "Step n of 4" or controls), (3) run the stress script on a
phone, commit the rewritten `docs/BENCHMARKS.md`, (4) add a Part 6 section to `docs/PROGRESS.md`, commit, push.

## Set up a new machine (Windows)

1. Android Studio (its bundled JBR is JDK 21) and Android SDK platform 35 (compileSdk/targetSdk 35, minSdk 26).
2. Clone the repo. Create `android/local.properties` (untracked): `sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk`.
3. `android/gradle.properties` pins `org.gradle.java.home=C:/Program Files/Android/Android Studio/jbr`.
   Edit that path if Android Studio lives elsewhere. Never run Gradle on JDK 8.
4. If Java's IPv6 path times out on your network: `export GRADLE_OPTS=-Djava.net.preferIPv4Stack=true`.
5. Python with `numpy` only if you regenerate fixtures: `python fixtures/generate_fixtures.py`.

## Commands (Git Bash, from `android/`)

```bash
export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr"
# Verify gate (what "done" means): ~5 min
./gradlew :core-physics:test :core-vision:test :core-slm:testDebugUnitTest testDebugUnitTest lintDebug assembleDebug
# Screenshots into docs/screenshots/
./gradlew :app:testDebugUnitTest -Pscreenshots
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk` (~97 MB). Gate result at Part 5: 240 test cases, 0 failures.

## Run it on a phone

```bash
adb install -r -t android/app/build/outputs/apk/debug/app-debug.apk
scripts/stress_test_adb.sh -n 15 -e both          # 15 Demo Replay cycles per experiment; rewrites docs/BENCHMARKS.md
```
- Needs USB debugging. Only debuggable builds honour the harness extras (`--ez hud true`, `--ei stress_cycles N`,
  `--es stress_experiment bounce|pendulum`).
- In the app: "Demo Replay" works without a camera. Live runs need CAMERA + RECORD_AUDIO.
- HUD: tap the small "HUD" chip under the phase header.
- Real coach model (optional): sideload a quantized Qwen2.5-1.5B-Instruct `.litertlm` (≥ 50 MB) into
  `/sdcard/Android/data/com.prayoglens.predict/files/models/`. Without it the grounded template coach answers
  and the badge says so.
- Hindi voice needs the device's offline hi-IN TTS/STT packs; otherwise the app falls back to typing.
- Git Bash rewrites `/data/...` arguments: `export MSYS_NO_PATHCONV=1` when calling `adb push/shell` by hand.

## Decisions and gotchas worth knowing

- Kotlin 2.4.0 (LiteRT-LM needs Kotlin 2.4 metadata). LiteRT-LM pinned to **0.19.1**: 0.20+ pull LiteRT 2.x, which
  removes `Delegate`/the gpu package that `:core-vision` uses (it stays on LiteRT 1.4.2). Streaming call there is
  `sendMessageAsync`. Guava is an explicit `:app` dependency.
- Guardrail tolerance is ±2% (CLAUDE.md) not the blueprint's 2.5%.
- Vision and the SLM never hold memory together: camera unbind → tracker close → GC hint → Phase A RSS → model.
- Robolectric has no `PdfDocument`; report tests draw onto a bitmap canvas.
- A built-in safety check blocks `rm -rf *`; use fresh folders.
- Commit trailer: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Don't commit `local.properties` or `.claude/settings.local.json`.
- Standing instruction from the user: execute the requested Part cleanly, don't propose scope cuts, don't ask clarifying
  questions before coding, run `/verify` before claiming done, update `docs/PROGRESS.md` per Part.

## Remaining Parts (blueprint summary)

### Part 7 — `web-sandbox/` (zero-login static web app)
Vite + React + TypeScript, deployable to Cloudflare Pages / Vercel / GitHub Pages.
1. Port `BouncePhysicsSolver`, `PendulumPhysicsSolver`, `MisconceptionDiagnoser` to `src/physics/` matching `docs/CONTRACTS.md`.
2. Bundle 3 real datasets from `fixtures/` (ping-pong on tile, ping-pong on carpet, large-angle ID-lanyard pendulum).
3. Judge flow above the fold: Predict (draw on canvas) → Observe (60 FPS playback, measured + ideal ghost, WebAudio
   `StereoPannerNode` sonification: left = prediction, right = reality) → Explain (grounded Socratic diagnosis, exact JSON
   residuals, shame-free tag, "Ask What-If" pills).
4. `/benchmarks` tab from `docs/BENCHMARKS.md`; downloadable self-contained offline HTML Lab Card (~25 KB, no external scripts).
5. Vitest parity tests against Kotlin golden outputs; Playwright + `@axe-core/playwright` E2E: 0 console errors,
   0 WCAG 2.1 AA/AAA violations, no horizontal overflow at 320 px and 1440 px. Run `/verify`.
Exit gate: `npm run test`, `npm run build`, Playwright + axe all pass.

### Part 8 — final audit and submission package
1. `/judge-audit` over the repo; fix every P0.
2. Root `README.md`: hook line, live web sandbox link, release APK link, architecture diagram (two-phase memory handoff),
   verified benchmarks table taken only from `docs/BENCHMARKS.md`, honest limitations and guardrails section
   (sunlight glare, soft-carpet acoustics, offline Hindi pack prerequisite), full AI/model transparency.
Exit gate: README claims all trace to measured numbers in the repo.

## Prompt to resume in Claude Code on the new machine

> Read CLAUDE.md, HANDOFF.md, docs/CONTRACTS.md and docs/PROGRESS.md. Finish Part 6 per the "Part 6 TODO" list in
> HANDOFF.md (run the gate, fix anything red, write the Part 6 section in docs/PROGRESS.md, commit, push). Then start Part 7.
