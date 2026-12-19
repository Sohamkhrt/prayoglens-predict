# PrayogLens Predict · Web Sandbox

A zero-login, offline web version of the Predict → Observe → Explain loop, running on the repository's real fixture
data. No account, no network calls after the page loads, no tracking.

## What it does

1. **Predict**: draw the ball's height (or the badge's swing angle) over time on a canvas, or use the slider
   ("each bounce keeps X% of the one before"). Optional one-tap question: would a heavier object fall faster?
2. **Observe**: plays the recorded run at 60 FPS (bounce in real time, pendulum at 2×). Three balls or bobs move side
   by side (you, nature, textbook ideal) above a chart with the measured curve, your prediction and the dashed ideal
   ghost. With sound on, a WebAudio `StereoPannerNode` puts your prediction in the left ear and nature in the right ear;
   each pitch follows its curve.
3. **Explain**: the grounded Socratic payload (headline "Your Intuition vs. Nature", a shame-free label, questions,
   next step), the grounded facts table, measurement notes, the exact residuals as JSON, and "Ask What-If" pills that
   re-run the diagnosis on another dataset or another prediction.

Also: a **Benchmarks** tab (`#/benchmarks`) rendered at build time from `docs/BENCHMARKS.md`, and a downloadable
**Lab Card**: one self-contained HTML file (about 12 KB, inline CSS and SVG, no scripts, no external requests).

## Data

| Dataset | Source |
| --- | --- |
| Ping-pong on tile | `fixtures/bounce_pingpong_trajectory.json` + impacts heard in `bounce_pingpong_tile.wav` |
| Ping-pong on carpet | `fixtures/bounce_pingpong_carpet_trajectory.json` + impacts heard in `bounce_pingpong_carpet.wav` |
| Pendulum, 28° release | `fixtures/pendulum_large_angle.json` |
| Pendulum, 10° release (What-If) | `fixtures/pendulum_small_angle.json` |

The fixtures are generated deterministically by `fixtures/generate_fixtures.py`. Impact times are what the Kotlin
`AcousticBounceDetector` hears in each WAV (`src/data/acoustic_impacts.json`, written by `GoldenExportTest`). On
carpet it hears only the first, loudest impact, so the solver takes the flight times from the camera track instead and
says so in the measurement notes.

## How the numbers are made

`src/physics/` is a line-by-line TypeScript port of `:core-physics` (`BouncePhysicsSolver`, `PendulumPhysicsSolver`,
`MisconceptionDiagnoser`, `SocraticPayloadBuilder`, `Numerics`). Coordinates are rounded with `Math.fround` where
Kotlin uses `Float`, and `formatFixed` reproduces Kotlin's `String.format` rounding (HALF_UP on the shortest decimal),
so coach text matches character for character. `src/sketch/sketchMath.ts` ports the app's `SketchMath`.

Parity: `android/core-audio-dsp/src/test/kotlin/com/prayoglens/audio/GoldenExportTest.kt` runs the real Kotlin
pipeline on every dataset and 8 to 10 prediction cases each and writes `src/data/golden.json`. `tests/parity.test.ts`
runs the TypeScript port on the same inputs: numbers must agree to 1e-9 (relative), curve points to 3e-7, and every
string exactly. To refresh after an intended Kotlin change: `./gradlew :core-audio-dsp:testDebugUnitTest -PwriteGolden`
from `android/` (without the flag that test fails when the committed file is stale).

No language model runs in the browser: the coach text is the grounded template, the same one the Android app falls
back to when its on-device model output fails the numeric guardrail.

## Commands

```bash
npm ci
npm run dev         # local dev server
npm run typecheck
npm run test        # Vitest: parity with Kotlin, formatting, sketch math, Lab Card, Markdown reader
npm run build       # static site in dist/
npm run e2e         # builds, then Playwright + axe in Chromium
```

The E2E suite checks: 0 console errors, 0 axe violations for WCAG 2.1 A/AA/AAA plus best practices, no horizontal
overflow at 320 px and 1440 px, all three steps above the fold at 1440 × 900, no request leaves the site, and the lab
still works with the network cut after the first load.

## Deploy

`dist/` is a static site with relative paths (`base: "./"`) and hash routing, so it works from any folder: GitHub
Pages, Cloudflare Pages (build command `npm run build`, output `dist`, root `web-sandbox`), Vercel (same settings) or
opened from disk via `npm run preview`. Production builds carry a strict Content-Security-Policy (`default-src 'self'`).
