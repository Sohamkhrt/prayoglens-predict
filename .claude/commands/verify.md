Run the complete verification gate for the current workspace:
1. If inside `android/` or root with Gradle: with `JAVA_HOME` set to the Android Studio JBR (JDK 21),
   run `./gradlew :core-physics:test testDebugUnitTest lintDebug assembleDebug` from `android/`
   (`:core-physics` is a pure JVM module, so `testDebugUnitTest` alone skips it).
2. If `web-sandbox/` was modified: run `cd web-sandbox && npm run typecheck && npm run test && npm run build`.
3. Scan changed files for `TODO`, `FIXME`, hardcoded API keys, or empty catch blocks.
4. Summarize exact pass/fail counts. If ANYTHING fails, diagnose the root cause, fix it,
   and re-run until exit code is 0. Do not stop on warnings that indicate broken builds.
