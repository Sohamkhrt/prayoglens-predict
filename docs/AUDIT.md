# Part 8 audit (hostile-judge pass, 2026-12-18)

Scope: the whole repository at the Part 7 head. Checks: offline mode, README vs code, accessibility and permission
handling, leftover debug output, absolute paths and committed build artifacts.

## P0 (blockers): all fixed in Part 8

| # | Finding | Fix |
| --- | --- | --- |
| 1 | No root `README.md`: a judge landing on the repo had no hook, no run instructions, no limitations, no model disclosure. | Added `README.md`: hook, sandbox and APK status, mermaid diagram of the two-phase handoff, benchmark table copied from `docs/BENCHMARKS.md`, limitations, AI/model transparency, build steps. Every number traces to `docs/BENCHMARKS.md`. |
| 2 | Denying camera or microphone on the home screen did nothing: the prompt closed and the student got no reason or way forward. | `permissionOutcomeNote()` in `SessionScreens.kt` now says which permission is off and points to Demo Replay Mode or Settings (polite live region). `PermissionNoteTest` (3 tests). |
| 3 | `docs/BENCHMARKS.md` test counts were stale after Parts 7–8 (`:core-audio-dsp` 35, `:app` 87). | Updated to the measured 38 and 90. |

## Checked and clean

- Offline: the merged Android manifest has no `INTERNET` permission (only `CAMERA`, `RECORD_AUDIO` and androidx's
  internal receiver permission). No HTTP client in any `src/main`. The web sandbox makes no off-site requests (Playwright
  asserts it) and works with the network cut. No login, no API key anywhere.
- Debug output: no `Log.d`/`Log.v`/`println`/`printStackTrace` in `src/main`; `PrayogMetrics`/`PrayogStress` logcat
  lines are the documented profiling output. No `TODO`/`FIXME`/empty `catch` in sources or tests.
- Artifacts: no `build/`, `dist/`, `node_modules/`, `.apk` or `test-results/` tracked. `web-sandbox/src/data/golden.json`
  is generated but tracked on purpose, and `GoldenExportTest` fails if it goes stale.
- Accessibility (web): axe WCAG 2.1 A/AA/AAA + best practices report 0 violations on every screen at 320 and 1440 px.
  Accessibility (Android): icons and images have `contentDescription`; the one `null` is the decorative, 45%-alpha frozen
  camera frame behind the labelled curve overlay.

## P1 (polish): left open, with reasons

| # | Finding | Why it is not fixed here |
| --- | --- | --- |
| 1 | `android/gradle.properties` pins `org.gradle.java.home` to a Windows path, so a clean clone elsewhere fails until overridden. | The pin is the documented toolchain setup for the main dev box (`CLAUDE.md`). README explains the `-Dorg.gradle.java.home` override. |
| 2 | No launcher icon (`MissingApplicationIcon` lint warning); 6 other lint warnings of the same kinds as Part 5. | Cosmetic; 0 lint errors. |
| 3 | No public URL for the web sandbox and no published release APK. | Publishing needs the owner's hosting and GitHub release; the README says so instead of linking something that does not exist. |
| 4 | Android colour contrast is not machine-checked the way the web build is. | Needs an on-device accessibility scan (Accessibility Scanner) on a phone. |
| 5 | Phone-only checks still open: 15-cycle stress run, model tokens/s, Phase A/B RSS, delegates, Hindi packs. | Need a physical device; `docs/BENCHMARKS.md` marks them "not measured". |
