Profile the connected Android device over ADB in Airplane Mode:
1. Verify device via `adb devices`.
2. Install debug/release APK via `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`.
3. Clear logcat (`adb logcat -c`) and stream `PrayogMetrics` tags while capturing:
   - `adb shell dumpsys meminfo <package>` during Phase A (Capture) and Phase B (SLM)
   - Thermal zone temps (`adb shell dumpsys thermalservice`)
4. Parse results into a clean Markdown table and append to `docs/BENCHMARKS.md`.
