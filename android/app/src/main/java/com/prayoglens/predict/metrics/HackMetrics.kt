package com.prayoglens.predict.metrics

import com.prayoglens.contracts.SessionPhase
import com.prayoglens.slm.CoachMode
import com.prayoglens.slm.CoachReply
import com.prayoglens.slm.FallbackReason

/** Which of the two memory phases the session is in (CLAUDE.md rule 3). */
enum class MemoryPhase(val label: String, val code: String) {
    IDLE("Idle", "-"),
    A_VISION("Phase A: Vision", "A"),
    B_SLM("Phase B: SLM", "B"),
    ;

    companion object {
        fun of(phase: SessionPhase): MemoryPhase = when (phase) {
            SessionPhase.IDLE -> IDLE
            SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION -> A_VISION
            SessionPhase.REASONING_SLM, SessionPhase.COACHING -> B_SLM
        }
    }
}

/** Guardrail line for the HUD. Only a model reply that passed the check is "VERIFIED". */
enum class GuardrailStatus(val label: String) {
    NONE("—"),
    VERIFIED("VERIFIED"),
    CAUGHT("CAUGHT → TEMPLATE"),
    TEMPLATE("TEMPLATE (no model)"),
    ;

    companion object {
        fun of(reply: CoachReply?): GuardrailStatus = when {
            reply == null -> NONE
            reply.mode == CoachMode.ON_DEVICE_MODEL && reply.reason == FallbackReason.NONE -> VERIFIED
            reply.reason == FallbackReason.NUMBER_CHECK_FAILED || reply.reason == FallbackReason.TONE_CHECK_FAILED -> CAUGHT
            else -> TEMPLATE
        }
    }
}

/** Everything the HackTracker HUD shows, in display units. Null means "not measured (yet)". */
data class HackMetrics(
    val phase: MemoryPhase = MemoryPhase.IDLE,
    val run: Int = 0,
    val visionFps: Double? = null,
    /** "NPU" / "GPU" / "CPU_XNNPACK" / "CV_FALLBACK"; null before the first live frame. */
    val delegate: String? = null,
    /** Camera-vs-microphone clock offset applied to the bounce track, in ms. */
    val acousticSyncMs: Double? = null,
    val tokensPerSecond: Double? = null,
    val guardrail: GuardrailStatus = GuardrailStatus.NONE,
    val nativeHeapMb: Double = 0.0,
    val dalvikHeapMb: Double = 0.0,
    /** Resident set size of the whole process; includes model memory the native heap counter misses. */
    val rssMb: Double? = null,
    /** `PowerManager.THERMAL_STATUS_*` name, e.g. "NONE", "MODERATE". */
    val thermal: String = "UNKNOWN",
    val offline: OfflineBadge = OfflineBadge.UNKNOWN,
    /** Scan-a-question reader, solver-bridge and animation figures. */
    val scan: ScanMetrics = ScanMetrics(),
)

/**
 * "OFFLINE 100%" is earned, not painted on: it needs the app to hold no INTERNET permission at all
 * (so it cannot open a socket) — airplane mode alone does not prove that.
 */
enum class OfflineBadge(val label: String) {
    OFFLINE_100("OFFLINE 100%"),
    AIRPLANE_ONLY("AIRPLANE MODE (app could go online)"),
    NETWORK_POSSIBLE("NETWORK POSSIBLE"),
    UNKNOWN("OFFLINE ?"),
    ;

    companion object {
        fun of(hasInternetPermission: Boolean, airplane: Boolean): OfflineBadge = when {
            !hasInternetPermission -> OFFLINE_100
            airplane -> AIRPLANE_ONLY
            else -> NETWORK_POSSIBLE
        }
    }
}

object MetricsFormat {
    /** One-line text the HUD shows for each row; also used by content descriptions. */
    fun fps(v: Double?) = v?.let { "%.1f fps".format(java.util.Locale.US, it) } ?: "— (no live camera)"
    fun ms(v: Double?) = v?.let { "%+.1f ms".format(java.util.Locale.US, it) } ?: "—"
    fun tps(v: Double?) = v?.let { "%.1f tok/s".format(java.util.Locale.US, it) } ?: "—"
    fun mb(v: Double?) = v?.let { "%.0f MB".format(java.util.Locale.US, it) } ?: "—"

    /**
     * Structured `PrayogMetrics` logcat line: space-separated `key=value`, no spaces inside values,
     * so `scripts/stress_test_adb.sh` (and awk/grep) can parse it without a JSON library.
     */
    fun logLine(event: String, m: HackMetrics, tMs: Long): String = buildString {
        append("event=").append(event)
        append(" run=").append(m.run)
        append(" phase=").append(m.phase.code)
        append(" t_ms=").append(tMs)
        append(" fps=").append(m.visionFps?.let { "%.1f".format(java.util.Locale.US, it) } ?: "na")
        append(" delegate=").append(m.delegate ?: "na")
        append(" acoustic_dt_ms=").append(m.acousticSyncMs?.let { "%.1f".format(java.util.Locale.US, it) } ?: "na")
        append(" tok_s=").append(m.tokensPerSecond?.let { "%.1f".format(java.util.Locale.US, it) } ?: "na")
        append(" guardrail=").append(m.guardrail.name)
        append(" native_mb=").append("%.1f".format(java.util.Locale.US, m.nativeHeapMb))
        append(" dalvik_mb=").append("%.1f".format(java.util.Locale.US, m.dalvikHeapMb))
        append(" rss_mb=").append(m.rssMb?.let { "%.1f".format(java.util.Locale.US, it) } ?: "na")
        append(" thermal=").append(m.thermal)
        append(" offline=").append(m.offline.name)
    }
}
