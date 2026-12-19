#!/usr/bin/env bash
# PrayogLens Predict — ADB stress harness.
#
# Launches the DEBUG build in Demo Replay Mode on a connected device and drives N back-to-back
# Phase A (vision) -> Phase B (SLM coach) -> Retest cycles through the real session state machine
# (the app's debug-only StressRunner; release builds ignore the launch extras). Then it reads what
# the app logged (tags PrayogMetrics / PrayogStress), the crash buffer and gfxinfo, and rewrites the
# measured block of docs/BENCHMARKS.md. Every number in that block comes from this run.
#
# Usage: scripts/stress_test_adb.sh [-n CYCLES] [-e bounce|pendulum|both] [-s SERIAL] [-i APK] [-o OUT.md]
#                                   [-t TIMEOUT_SEC] [-h]
# Exit:  0 = all cycles finished with 0 crashes / 0 OOMs; 1 = a failure; 2 = bad usage / no device.
set -uo pipefail

CYCLES=15
EXPERIMENT=bounce
SERIAL=""
APK=""
PKG="com.prayoglens.predict"
TIMEOUT=900
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/docs/BENCHMARKS.md"

usage() { sed -n '2,/^set -uo/p' "${BASH_SOURCE[0]}" | sed '$d' | sed 's/^# \{0,1\}//'; }

while getopts "n:e:s:i:o:t:h" opt; do
  case "$opt" in
    n) CYCLES="$OPTARG" ;;
    e) EXPERIMENT="$OPTARG" ;;
    s) SERIAL="$OPTARG" ;;
    i) APK="$OPTARG" ;;
    o) OUT="$OPTARG" ;;
    t) TIMEOUT="$OPTARG" ;;
    h) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
  esac
done
case "$CYCLES" in ''|*[!0-9]*) echo "CYCLES must be a positive integer" >&2; exit 2 ;; esac
[ "$CYCLES" -ge 1 ] || { echo "CYCLES must be >= 1" >&2; exit 2; }
case "$EXPERIMENT" in bounce|pendulum|both) ;; *) echo "experiment must be bounce, pendulum or both" >&2; exit 2 ;; esac

export MSYS_NO_PATHCONV=1   # Git Bash on Windows would rewrite /data/... style arguments
ADB="${ADB:-adb}"
command -v "$ADB" >/dev/null 2>&1 || ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
command -v "$ADB" >/dev/null 2>&1 || [ -x "$ADB" ] || { echo "adb not found (set ADB=/path/to/adb)" >&2; exit 2; }
A=("$ADB"); [ -n "$SERIAL" ] && A+=(-s "$SERIAL")

devices=$("${A[@]}" devices 2>/dev/null | awk 'NR>1 && $2=="device"{print $1}')
[ -n "$devices" ] || { echo "No device in 'device' state. Connect one (USB debugging on) or start an emulator." >&2; exit 2; }
if [ -z "$SERIAL" ] && [ "$(echo "$devices" | wc -l)" -gt 1 ]; then
  echo "More than one device connected; pass -s SERIAL:" >&2; echo "$devices" >&2; exit 2
fi

sh() { "${A[@]}" shell "$@" | tr -d '\r'; }
prop() { sh getprop "$1"; }

if [ -n "$APK" ]; then
  echo "Installing $APK ..."
  "${A[@]}" install -r -t "$APK" >/dev/null || { echo "install failed" >&2; exit 1; }
fi
sh pm list packages "$PKG" | grep -q "package:$PKG\$" || { echo "$PKG is not installed; pass -i path/to/app-debug.apk" >&2; exit 2; }
sh dumpsys package "$PKG" | grep -q "DEBUGGABLE" || { echo "$PKG is not a debuggable build; the stress hooks are disabled in release builds" >&2; exit 2; }

MODEL=$(prop ro.product.model); ANDROID=$(prop ro.build.version.release); SDK=$(prop ro.build.version.sdk)
ABI=$(prop ro.product.cpu.abi); SOC=$(prop ro.soc.model); [ -n "$SOC" ] || SOC=$(prop ro.hardware)
KIND="physical device"
[ "$(prop ro.kernel.qemu)" = "1" ] || [ -n "$(prop ro.boot.qemu.avd_name)" ] && KIND="EMULATOR (numbers are not phone performance)"
WHEN=$(date '+%Y-%m-%d %H:%M')
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

run_one() { # $1 = experiment ; appends to $WORK/metrics.log, $WORK/stress.log ; sets RESULT_*
  local exp="$1" start_ts pid0 pid1 deadline status="RUNNING"
  sh am force-stop "$PKG"
  "${A[@]}" logcat -c
  sh dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1
  sh am start -W -n "$PKG/.MainActivity" --ez hud true --ei stress_cycles "$CYCLES" --es stress_experiment "$exp" >/dev/null
  sleep 2
  pid0=$(sh pidof "$PKG")
  deadline=$(( $(date +%s) + TIMEOUT ))
  while [ "$status" = "RUNNING" ]; do
    sleep 3
    sh pidof "$PKG" >/dev/null || status="PROCESS_DIED"
    "${A[@]}" logcat -d -s PrayogStress:I | tr -d '\r' > "$WORK/stress.$exp.log"
    grep -q "DONE cycles=" "$WORK/stress.$exp.log" && status="DONE"
    grep -q " FAIL " "$WORK/stress.$exp.log" && status="FAIL"
    [ "$(date +%s)" -ge "$deadline" ] && status="TIMEOUT"
    printf '\r  %s: %s cycles done ...' "$exp" "$(grep -c ' CYCLE ' "$WORK/stress.$exp.log")"
  done
  echo
  pid1=$(sh pidof "$PKG")
  "${A[@]}" logcat -d -s PrayogMetrics:I | tr -d '\r' > "$WORK/metrics.$exp.log"
  "${A[@]}" logcat -d -b crash | tr -d '\r' > "$WORK/crash.$exp.log"
  "${A[@]}" logcat -d | tr -d '\r' | grep -E "OutOfMemoryError|lowmemorykiller|Out of memory|FATAL EXCEPTION" > "$WORK/oom.$exp.log"
  sh dumpsys gfxinfo "$PKG" > "$WORK/gfx.$exp.log" 2>&1
  eval "STATUS_$exp=$status"
  eval "PID_CHANGED_$exp=$([ -n "$pid0" ] && [ "$pid0" = "$pid1" ] && echo no || echo yes)"
}

EXPS=("$EXPERIMENT"); [ "$EXPERIMENT" = both ] && EXPS=(bounce pendulum)
for e in "${EXPS[@]}"; do echo "Running $CYCLES cycles: $e"; run_one "$e"; done

# ---- analyse -------------------------------------------------------------------------------
# PrayogMetrics lines are `key=value` tokens; take the peak per memory phase (A = vision, B = SLM).
analyse() { # $1 = metrics file
  awk '
    { for (i = 1; i <= NF; i++) { split($i, kv, "="); if (kv[2] != "") v[kv[1]] = kv[2] }
      if (v["event"] == "") next
      p = v["phase"]; if (p != "A" && p != "B") next
      n[p]++
      if (v["rss_mb"] != "na" && v["rss_mb"] + 0 > rss[p] + 0) rss[p] = v["rss_mb"]
      if (v["native_mb"] + 0 > nat[p] + 0) nat[p] = v["native_mb"]
      if (v["dalvik_mb"] + 0 > dal[p] + 0) dal[p] = v["dalvik_mb"]
      if (v["fps"] != "na" && v["fps"] + 0 > fps + 0) fps = v["fps"]
      if (v["delegate"] != "na") del = v["delegate"]
      if (v["acoustic_dt_ms"] != "na") { sync = v["acoustic_dt_ms"]; syncn++ }
      if (v["tok_s"] != "na") tok = v["tok_s"]
      if (v["thermal"] != "") th[v["thermal"]]++
      if (v["run"] + 0 > runs + 0) runs = v["run"]
      guard[v["guardrail"]]++
      off = v["offline"]
    }
    END {
      printf "RSS_A=%s\nRSS_B=%s\nNAT_A=%s\nNAT_B=%s\nDAL_A=%s\nDAL_B=%s\n", rss["A"]+0, rss["B"]+0, nat["A"]+0, nat["B"]+0, dal["A"]+0, dal["B"]+0
      printf "FPS=%s\nDELEGATE=%s\nSYNC=%s\nTOK=%s\nRUNS=%s\nOFFLINE=%s\nLINES=%d\n", (fps == "" ? "na" : fps), (del == "" ? "na" : del), (syncn ? sync : "na"), (tok == "" ? "na" : tok), runs + 0, off, n["A"] + n["B"]
      s = ""; for (k in th) s = s (s ? "," : "") k; printf "THERMAL=%s\n", (s == "" ? "na" : s)
      g = ""; for (k in guard) g = g (g ? "," : "") k; printf "GUARD=%s\n", g
    }' "$1"
}
jank() { # $1 = gfxinfo dump
  awk '
    /^Total frames rendered:/ { total = $4 }
    /^Janky frames:/ { janky = $3; pct = $4 }
    /^50th percentile:/ { p50 = $3 } /^90th percentile:/ { p90 = $3 }
    /^95th percentile:/ { p95 = $3 } /^99th percentile:/ { p99 = $3 }
    END { printf "FR_TOTAL=%s\nFR_JANKY=\"%s %s\"\nFR_P50=%s\nFR_P90=%s\nFR_P95=%s\nFR_P99=%s\n", total+0, janky+0, pct, (p50==""?"na":p50), (p90==""?"na":p90), (p95==""?"na":p95), (p99==""?"na":p99) }' "$1"
}

ROWS=""
DETAIL=""
FAILED=0
for e in "${EXPS[@]}"; do
  eval "$(analyse "$WORK/metrics.$e.log")"
  eval "$(jank "$WORK/gfx.$e.log")"
  eval "status=\$STATUS_$e; pidchg=\$PID_CHANGED_$e"
  cycles_ok=$(grep -c ' CYCLE .* ok' "$WORK/stress.$e.log")
  crashes=$(grep -c "FATAL EXCEPTION" "$WORK/crash.$e.log")
  ooms=$(grep -c "OutOfMemoryError" "$WORK/oom.$e.log")
  lmk=$(grep -c -E "lowmemorykiller|Out of memory" "$WORK/oom.$e.log")
  [ "$status" = DONE ] && [ "$cycles_ok" -eq "$CYCLES" ] && [ "$crashes" -eq 0 ] && [ "$ooms" -eq 0 ] && [ "$pidchg" = no ] || FAILED=1
  ROWS="$ROWS| $e | $cycles_ok / $CYCLES | $status | $crashes | $ooms | $lmk | $RSS_A MB | $RSS_B MB | $NAT_A / $NAT_B MB | $DAL_A / $DAL_B MB | $FR_TOTAL ($FR_JANKY) | $FR_P50 / $FR_P90 / $FR_P99 | $THERMAL | $GUARD |
"
  DETAIL="$DETAIL- **$e**: Phase A peak RSS $RSS_A MB → Phase B peak RSS $RSS_B MB; delegate \`$DELEGATE\`; vision FPS (peak sampled) \`$FPS\`; acoustic Δt sync \`$SYNC\` ms; SLM decode \`$TOK\` tok/s; metrics lines parsed: $LINES; app process restarted: $pidchg; offline badge: \`$OFFLINE\`.
"
done

BLOCK="$WORK/block.md"
cat > "$BLOCK" <<BLK
_Measured by \`scripts/stress_test_adb.sh\` on $WHEN — **$KIND**: $MODEL, Android $ANDROID (API $SDK), $ABI, $SOC. Demo Replay Mode, $CYCLES cycles per experiment, debug build._

| Experiment | Cycles OK | Result | Crashes | OOMs | LMK kills | Peak RSS Phase A | Peak RSS Phase B | Native heap A / B | Dalvik heap A / B | Frames (janky) | Frame ms p50 / p90 / p99 | Thermal seen | Guardrail seen |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
$ROWS
$DETAIL
Frame timing is from \`dumpsys gfxinfo\` (UI thread, Demo Replay is mostly Compose screens, not the live camera). Phase A/B memory is process RSS from \`/proc/self/status\` sampled at every phase transition; "n/a" means the value was not logged. A run with no sideloaded \`.litertlm\` model exercises the template coach, so SLM decode shows \`na\`.
BLK

mkdir -p "$(dirname "$OUT")"
[ -f "$OUT" ] || printf '# Benchmarks\n\n## On-device stress run\n\n<!-- STRESS:BEGIN -->\n<!-- STRESS:END -->\n' > "$OUT"
grep -q '<!-- STRESS:BEGIN -->' "$OUT" || { echo "markers missing in $OUT" >&2; exit 1; }
awk -v blockfile="$BLOCK" '
  /<!-- STRESS:BEGIN -->/ { print; while ((getline line < blockfile) > 0) print line; skip = 1; next }
  /<!-- STRESS:END -->/ { skip = 0 }
  !skip { print }' "$OUT" > "$WORK/out.md" && cp "$WORK/out.md" "$OUT"

cat "$BLOCK"
if [ "$FAILED" -eq 0 ]; then echo "PASS: $CYCLES cycles, 0 crashes, 0 OOMs. Wrote $OUT"; exit 0; fi
echo "FAIL: see the table above and the app's logcat (tags PrayogStress, PrayogMetrics). Wrote $OUT" >&2
exit 1
