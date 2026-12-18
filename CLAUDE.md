# PrayogLens Predict — Engineering Constitution

## Mission
Offline-first Predict-Observe-Explain (POE) AR Physics Lab & Socratic Voice Tutor.
Two locked experiments ONLY:
1. Ball Bounce & Restitution (40 mm ping-pong ball in-plane calibration)
2. Damped Pendulum / SHM (85.6 x 54 mm ID lanyard 1-sec static pre-release lock)

## Non-Negotiable Architecture Rules
1. DETERMINISTIC PHYSICS TRUTH: The LLM NEVER computes g, e, energy loss, or damping.
   All numbers come strictly from `:core-physics` JSON (`PhysicsResult`).
2. ZERO-HALLUCINATION GUARDRAIL: Every numeric token in SLM output MUST be verified
   against `PhysicsResult` (±2% tolerance) before TTS speaks it. On mismatch, fall back
   to the grounded template engine.
3. TWO-PHASE STAGED MEMORY LIFECYCLE: Vision and SLM NEVER hold memory concurrently.
   Enforce strict state transitions:
   IDLE -> CALIBRATING -> PREDICTING -> CAPTURING -> RELEASING_VISION -> REASONING_SLM -> COACHING.
   CameraX analyzers and LiteRT vision interpreters MUST call `.close()` / unbind before
   `SlmEngine.load()` runs.
4. GRACEFUL DEGRADATION:
   - Vision delegate cascade: Hexagon NPU -> GPU -> XNNPACK -> HSV+Kalman CPU fallback.
   - Audio Δt bounce timing MUST work independently if vision drops frames due to blur.
   - SLM adapter MUST sit behind `SlmEngine` interface with an instant deterministic fallback.
5. SHAME-FREE TONE & ACCESSIBILITY: Never say "You failed" or "Wrong." Frame gaps as
   "Intuition vs. Nature" with clear next steps. All interactive controls need contentDescriptions,
   48dp touch targets, and stereo audio curve sonification.
6. NO PLACEHOLDERS OR FAKE TESTS: Never leave `TODO`, `NotImplementedError`, or mocked-out
   assertions that always pass. Verify every Maven dependency resolves via Gradle.

## Toolchain (Windows dev box)
- Gradle MUST run on JDK 21 (Android Studio JBR). It is pinned in `android/gradle.properties`
  via `org.gradle.java.home`. The system default `java` is JDK 8 — never use it for Gradle.
- In a shell, set `JAVA_HOME=C:/Program Files/Android/Android Studio/jbr` before `gradlew`.
- Java's IPv6 path times out on this network. `gradle.properties` forces IPv4 for the daemon;
  for a fresh wrapper download also set `GRADLE_OPTS=-Djava.net.preferIPv4Stack=true`.
- Android SDK: `%LOCALAPPDATA%/Android/Sdk` (referenced from `android/local.properties`, untracked).
- Fixtures are regenerated with `python fixtures/generate_fixtures.py` (numpy, deterministic seed).

## Workflow Protocol
- Read `docs/CONTRACTS.md` and `docs/PROGRESS.md` before coding.
- Work strictly on the requested Part. Do NOT drift into later Parts.
- Run `/verify` before claiming a task is done.
- Update `docs/PROGRESS.md` with exact files changed and test metrics at the end of each Part.
