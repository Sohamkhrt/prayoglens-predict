package com.prayoglens.predict.ui

import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prayoglens.contracts.SessionPhase

/**
 * How a session screen arranges itself in the space it is given (below the phase header).
 *
 * - Phones in portrait: one column, exactly as before.
 * - Wide windows (phone landscape, tablet landscape, unfolded foldables): two panes. The graph,
 *   drawing canvas or replay sits on the left at its natural aspect ratio; the words and buttons
 *   scroll on the right. Without this, a full-width 1.1:1 graph is taller than a landscape screen.
 * - Tall but wide windows (tablet portrait): one column, capped at [MAX_COLUMN_DP] and centred so
 *   lines of text and buttons don't stretch across the whole tablet.
 */
data class LabLayout(val widthDp: Float, val heightDp: Float) {

    /** Two panes when the window is at least [TWO_PANE_MIN_DP] wide and landscape, or very wide. */
    val twoPane: Boolean
        get() = widthDp >= TWO_PANE_MIN_DP && (widthDp > heightDp || widthDp >= EXPANDED_MIN_DP)

    /** Width the single column actually uses. */
    val columnWidthDp: Float get() = minOf(widthDp, MAX_COLUMN_DP)

    companion object {
        /** Material's medium window-width breakpoint. */
        const val TWO_PANE_MIN_DP = 600f
        /** Material's expanded window-width breakpoint. */
        const val EXPANDED_MIN_DP = 840f
        const val MAX_COLUMN_DP = 640f
    }
}

/**
 * Screen orientation the activity should request in [phase].
 *
 * Live camera phases stay portrait: the IMU horizon math ([com.prayoglens.predict.sensors.HorizonMath])
 * and the camera-to-screen mapping assume device axes equal screen axes, which only holds in
 * portrait. Everything else (home, Demo Replay, the Explain screen) follows the device, so tablets
 * on a stand and phones turned sideways get the two-pane layout.
 */
fun orientationFor(phase: SessionPhase, demoMode: Boolean): Int =
    if (!demoMode && phase in LIVE_CAMERA_PHASES) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

private val LIVE_CAMERA_PHASES = setOf(
    SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION,
)

private val SCREEN_PADDING = 20.dp
private val PANE_GAP = 24.dp

/** One readable column: scrolls if asked, capped at [LabLayout.MAX_COLUMN_DP] and centred on wide screens. */
@Composable
internal fun ReadableColumn(
    spacing: Dp,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = LabLayout.MAX_COLUMN_DP.dp)
                .fillMaxSize()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = SCREEN_PADDING),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

/**
 * A screen with one main visual (graph, canvas or replay) and its controls.
 *
 * Narrow: [lead], then [visual], then [rest] in one column (scrolling if [scrollable]).
 * Wide ([LabLayout.twoPane]): [visual] fills the left pane without scrolling; [lead] and [rest]
 * scroll in the right pane. [visual] is told which arrangement it is in so it can size itself.
 */
@Composable
internal fun AdaptivePanes(
    spacing: Dp,
    scrollable: Boolean = true,
    lead: @Composable ColumnScope.() -> Unit = {},
    visual: @Composable ColumnScope.(twoPane: Boolean) -> Unit,
    rest: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = LabLayout(maxWidth.value, maxHeight.value)
        if (!layout.twoPane) {
            ReadableColumn(spacing, scrollable) {
                lead()
                visual(false)
                rest()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = SCREEN_PADDING),
                horizontalArrangement = Arrangement.spacedBy(PANE_GAP),
            ) {
                Column(
                    modifier = Modifier.weight(1.1f).fillMaxHeight().padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { visual(true) }
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    lead()
                    rest()
                }
            }
        }
    }
}
