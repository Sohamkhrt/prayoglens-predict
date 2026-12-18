package com.prayoglens.predict.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import com.prayoglens.predict.metrics.OfflineBadge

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
)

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
            Column(
                Modifier
                    .width(264.dp)
                    .background(LabColors.Background.copy(alpha = 0.88f), RoundedCornerShape(12.dp))
                    .border(1.dp, statusColor(metrics), RoundedCornerShape(12.dp))
                    .padding(10.dp)
                    .clearAndSetSemantics { contentDescription = hudDescription(metrics) },
            ) {
                Text("HACKTRACKER", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = statusColor(metrics), fontFamily = LabType.Telemetry)
                Spacer(Modifier.height(4.dp))
                hudRows(metrics).forEach { (k, v) ->
                    Column(Modifier.padding(vertical = 2.dp)) {
                        Text(k, fontSize = 10.sp, color = LabColors.TextMuted, fontFamily = LabType.Telemetry)
                        Text(
                            v,
                            fontSize = 12.sp,
                            color = if (v == OfflineBadge.OFFLINE_100.label || v == GuardrailStatus.VERIFIED.label) LabColors.Measured else LabColors.Text,
                            fontFamily = LabType.Telemetry,
                        )
                    }
                }
            }
        }
    }
}
