package com.prayoglens.predict.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prayoglens.predict.metrics.GuardrailStatus
import com.prayoglens.predict.metrics.HackMetrics
import com.prayoglens.predict.metrics.MemoryPhase
import com.prayoglens.predict.metrics.MetricsFormat
import com.prayoglens.predict.metrics.ScanMetrics
import com.prayoglens.predict.metrics.OfflineBadge

/** Panel width: fits the longest label + value on one line at 10/11 sp monospace. */
internal val HudPanelWidth = 292.dp

/**
 * Upper bound on the panel height. The app places the HUD 56 dp down (below the phase header); with the
 * 48 dp toggle this keeps the panel inside the 1.1:1 curve card (about 330 dp tall on a 400 dp-wide phone),
 * above the coaching controls.
 */
internal val HudPanelMaxHeight = 220.dp

/** One row per metric: label, value. Kept as data so tests and the screen reader read the same text. */
internal fun hudRows(m: HackMetrics): List<Pair<String, String>> = listOf(
    "Phase" to (m.phase.label + if (m.run > 0) "  · run ${m.run}" else ""),
    "Vision" to "${MetricsFormat.fps(m.visionFps)} · ${m.delegate ?: "no delegate yet"}",
    "Acoustic Δt sync" to MetricsFormat.ms(m.acousticSyncMs),
    "SLM decode" to MetricsFormat.tps(m.tokensPerSecond),
    "Guardrail" to m.guardrail.label,
    "Heap native / dalvik" to "${MetricsFormat.mb(m.nativeHeapMb)} / ${MetricsFormat.mb(m.dalvikHeapMb)}",
    "Process RSS" to MetricsFormat.mb(m.rssMb),
    "Thermal" to m.thermal,
    "Network" to m.offline.label,
) + scanRows(m.scan)

/** Extra rows once a question has been scanned; empty before, so the lab HUD is unchanged. */
internal fun scanRows(s: ScanMetrics): List<Pair<String, String>> {
    val tier = s.readerTier ?: return emptyList()
    return listOf(
        "Scan reader" to "${tier.badge} · ${s.readMs?.let { "$it ms" } ?: "—"}",
        "Reader vs solver" to "${s.vlmDisagreements} recomputed · ${s.abstains} retake prompt(s) · ${s.guardrailRejections} blocked",
        "Animation pacing" to (s.animMissPct?.let { "%.1f%% of ${s.animFrames} frames late".format(java.util.Locale.US, it) } ?: "not measured yet"),
    )
}

internal fun hudDescription(m: HackMetrics): String =
    "Profiling HUD. " + hudRows(m).joinToString(". ") { (k, v) -> "$k: $v" }

private fun statusColor(m: HackMetrics) = when {
    m.guardrail == GuardrailStatus.CAUGHT -> LabColors.Warning
    m.phase == MemoryPhase.B_SLM -> LabColors.Ideal
    else -> LabColors.Measured
}

/**
 * Toggleable profiling overlay ("HackTracker"). The panel has no pointer handlers, so touches on
 * AR controls underneath pass straight through it; only the 48dp toggle takes taps.
 */
@Composable
fun HackTrackerHud(
    metrics: HackMetrics,
    visible: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(onClick = onToggle)
                .semantics {
                    role = Role.Switch
                    contentDescription = "Profiling HUD"
                    stateDescription = if (visible) "On" else "Off"
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (visible) "HUD ●" else "HUD ○",
                style = LabType.telemetry,
                color = if (visible) LabColors.Measured else LabColors.TextMuted,
                modifier = Modifier
                    .background(LabColors.Surface.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (visible) {
            // One line per metric and an opaque panel: it stays inside the curve area, so it never hides
            // the phase header or the coaching controls below the chart, and nothing shows through it.
            Column(
                Modifier
                    .width(HudPanelWidth)
                    .background(LabColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, statusColor(metrics), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .clearAndSetSemantics { contentDescription = hudDescription(metrics) },
            ) {
                Text("HACKTRACKER", fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = statusColor(metrics), fontFamily = LabType.Telemetry)
                Spacer(Modifier.height(2.dp))
                hudRows(metrics).forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(k, fontSize = 10.sp, lineHeight = 14.sp, color = LabColors.TextMuted, fontFamily = LabType.Telemetry, maxLines = 1)
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            v,
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            color = if (v == OfflineBadge.OFFLINE_100.label || v == GuardrailStatus.VERIFIED.label) LabColors.Measured else LabColors.Text,
                            fontFamily = LabType.Telemetry,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
