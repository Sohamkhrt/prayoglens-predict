# Benchmarks

Every number here is either measured by a script/test in this repo or labelled as not measured.
Nothing is estimated. The on-device block below is rewritten by `scripts/stress_test_adb.sh`.

## Solver accuracy (JVM, golden fixtures)

Measured by `:core-physics` tests against `fixtures/` (deterministic seed). Source: `docs/PROGRESS.md`, Part 2.

| Quantity | Truth | Measured | Error |
| --- | --- | --- | --- |
| e, audio only | 0.78 | 0.7800 | < 0.001% |
| e, vision only | 0.78 | 0.7800 | < 0.01% |
| g, bounce (fused) | 9.81 | 9.832 | +0.22% |
| g, pendulum 28° | 9.81 | 9.809 | −0.01% |
| g, pendulum 10° | 9.81 | 9.811 | +0.01% |
| damping γ, 28° / 10° | 0.040 | 0.0398 / 0.0394 | −0.4% / −1.6% |
| release angle | 28° / 10° | 28.02° / 10.02° | 0.02° |

## Acoustic Δt precision (JVM, `fixtures/bounce_pingpong_tile.wav`)

−35 dBFS pink noise, 50 Hz hum, +25 ms echoes. Source: Part 2b.

- 5 of 5 impacts detected, 0 false positives; echoes rejected.
- Δt error ≤ 0.040 ms against the 8 ms budget.
- Cost 116 ms per 2.9 s clip on a desktop JVM (≈ 4% of real time).

Soft carpet (`fixtures/bounce_pingpong_carpet.wav`, e = 0.55, duller 0.9–2.6 kHz thuds, no echo). Source: Part 7,
`GoldenExportTest`.

- 1 of 4 impacts heard (the first, loudest one), 0 false positives. The later, quieter thuds stay under the onset threshold.
- With fewer than 3 sounds the solver falls back to the camera track: e = 0.5511 (truth 0.55, +0.2%), g = 9.801 m/s²
  (−0.09%), confidence 0.95, and the measurement notes say the sound timing was not used.

## Camera↔microphone alignment (JVM)

`LiveCaptureTest` recovers synthetic clock offsets of −90 … +120 ms and puts the camera track back on the
microphone timeline. The HUD's "Acoustic Δt sync" row shows the offset applied in a live run.

## Web sandbox (Part 7)

- TypeScript solver port vs Kotlin on all 4 datasets: largest relative difference in any solver number 3.5e-16;
  curve points and coach text identical (`web-sandbox/tests/parity.test.ts`, tolerance 1e-9).
- Production build: 355 KB JavaScript (109 KB gzip, includes all four fixtures), 6 KB CSS.
- Lab Card download: 12.2 KB (bounce) and 11.2 KB (pendulum), no scripts.
- Playwright + axe (Chromium): 0 console errors, 0 WCAG 2.1 A/AA/AAA violations, no horizontal overflow at 320 px
  and 1440 px.

## Coach latency and guardrail (JVM)

- Grounded template coach: asserted < 10 ms in `GuardedCoachTest`.
- `NumericHallucinationGuardrail` (±2%): 34 tests; rejects "55% energy loss" when the payload says 39.1%, accepts accurate paraphrases, and every English/Hindi template passes its own check.
- On-device model speed (tokens/s, load time) is **not measured yet**: it needs a sideloaded `.litertlm` file on a phone.

## Test counts

| Module | Tests |
| --- | --- |
| `:core-physics` | 58 |
| `:core-audio-dsp` | 38 (Part 7 gate, 2026-12-18) |
| `:core-vision` | 34 (× 2 variants) |
| `:core-slm` | 45 |
| `:app` | 90 (Part 8 gate, 2026-12-18) |
| `web-sandbox` Vitest | 82 (52 of them parity checks against the Kotlin golden outputs) |
| `web-sandbox` Playwright + axe | 7 |

## On-device stress run

Not run yet on a physical phone. Run it with a device attached (USB debugging) and the debug APK installed:

```bash
scripts/stress_test_adb.sh -i android/app/build/outputs/apk/debug/app-debug.apk -n 15 -e both
```

<!-- STRESS:BEGIN -->
_No run recorded yet._
<!-- STRESS:END -->

## How the numbers are produced

- HUD and `PrayogMetrics` logcat lines: `Debug.getNativeHeapAllocatedSize()`, `Runtime` heap, `/proc/self/status` VmRSS,
  `PowerManager.currentThermalStatus`, and vision FPS from the analyzer's frame counter between two samples.
- Native + Dalvik heap miss memory the model runtime maps itself, so process RSS is reported next to them.
- "OFFLINE 100%" is shown only when the app holds no `INTERNET` permission; airplane mode alone shows a weaker badge.
- Delegate names are `NPU`, `GPU`, `CPU_XNNPACK`, `CV_FALLBACK`.
