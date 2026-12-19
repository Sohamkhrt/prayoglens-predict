package com.prayoglens.predict.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.R

/**
 * "Poster" look: every screen is one flat, saturated colour block with black ink type and
 * line-art doodles, like a row of illustrated packaging.
 *
 * Two layers of colour:
 * - Poster blocks ([Tomato] … [Lavender]) carry black [Ink] text. Each block was picked so black
 *   text on it is at least 6:1 and [InkMuted] at least 4.5:1 (WCAG AA); Pink through Yellow pass 7:1.
 * - Ink panels ([Background], [Surface], [Grid], [Text]) hold the charts, the replay, the camera
 *   telemetry and the HUD. The three curve colours were tuned for a dark ground, so they stay on
 *   one: amber / cyan / light violet differ in luminance as well as hue, and every curve also has
 *   its own stroke pattern, so colour is never the only cue.
 */
object LabColors {
    // ---- Ink panels (dark): charts, replay, telemetry, HUD.
    val Background = Color(0xFF17130F)
    val Surface = Color(0xFF231D18)
    val SurfaceRaised = Color(0xFF2F2721)
    val Grid = Color(0xFF4A3F35)
    /** Text on an ink panel. */
    val Text = Color(0xFFFFF4E2)
    val TextMuted = Color(0xFFD8CBB8)

    /** Student prediction — dashed. */
    val Prediction = Color(0xFFFFB000)
    /** Measured path — solid, with impact ripples. */
    val Measured = Color(0xFF22D3EE)
    /** Textbook ideal ghost — dotted. */
    val Ideal = Color(0xFFD8CCFF)

    val Warning = Color(0xFFFFD166)

    // ---- Poster blocks (light, flat) with black ink on top.
    val Ink = Color(0xFF141210)
    val InkMuted = Color(0xFF2E2A26)
    val Paper = Color(0xFFFFF4E2)

    val Tomato = Color(0xFFFF5A3C)
    val Pink = Color(0xFFFF73B3)
    val Orange = Color(0xFFFF9A1F)
    val Teal = Color(0xFF2EC4B6)
    val Yellow = Color(0xFFFFD60A)
    val Green = Color(0xFF52C462)
    val Lavender = Color(0xFFAAB2E6)

    /** Background block for each step, so the four POE steps read as four different "boxes". */
    fun mood(phase: SessionPhase): Color = when (phase) {
        SessionPhase.IDLE -> Tomato
        SessionPhase.CALIBRATING -> Yellow
        SessionPhase.PREDICTING -> Pink
        SessionPhase.CAPTURING -> Teal
        SessionPhase.RELEASING_VISION, SessionPhase.REASONING_SLM -> Lavender
        SessionPhase.COACHING -> Orange
    }

    /** Card colour for each experiment on the home screen. */
    fun experiment(type: ExperimentType): Color = when (type) {
        ExperimentType.BALL_BOUNCE -> Yellow
        ExperimentType.DAMPED_PENDULUM -> Teal
    }
}

/** Hand-lettered display face for headlines, sans for reading, monospace for telemetry numbers. */
object LabType {
    /** Londrina Solid (SIL OFL 1.1, see docs/licenses). Latin only; other scripts fall back to the system font. */
    val Display = FontFamily(
        Font(R.font.londrina_solid_black, FontWeight.Black),
        Font(R.font.londrina_solid_regular, FontWeight.Normal),
    )
    val Body = FontFamily.SansSerif
    val Telemetry = FontFamily.Monospace

    /** Telemetry on an ink panel. */
    val telemetry = TextStyle(fontFamily = Telemetry, fontSize = 15.sp, color = LabColors.Text)

    /** Big poster headline (phase titles). */
    val poster = TextStyle(fontFamily = Display, fontWeight = FontWeight.Black, fontSize = 44.sp, lineHeight = 44.sp, letterSpacing = 0.5.sp)
}

@Composable
fun LabTheme(content: @Composable () -> Unit) {
    val base = Typography()
    val display = { s: TextStyle, size: Int -> s.copy(fontFamily = LabType.Display, fontWeight = FontWeight.Black, fontSize = size.sp, lineHeight = (size + 2).sp, letterSpacing = 0.4.sp) }
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = LabColors.Ink,
            onPrimary = LabColors.Paper,
            secondary = LabColors.Ink,
            onSecondary = LabColors.Paper,
            // Selected chips: solid ink with paper text, like a stamped label.
            secondaryContainer = LabColors.Ink,
            onSecondaryContainer = LabColors.Paper,
            tertiary = LabColors.Ink,
            background = LabColors.Tomato,
            onBackground = LabColors.Ink,
            surface = LabColors.Paper,
            onSurface = LabColors.Ink,
            surfaceVariant = LabColors.Paper,
            onSurfaceVariant = LabColors.InkMuted,
            outline = LabColors.Ink,
            outlineVariant = LabColors.Ink,
        ),
        typography = base.copy(
            headlineMedium = display(base.headlineMedium, 34),
            titleLarge = display(base.titleLarge, 30),
            titleMedium = display(base.titleMedium, 22),
            bodyLarge = base.bodyLarge.copy(fontFamily = LabType.Body, fontSize = 17.sp, lineHeight = 25.sp, letterSpacing = 0.3.sp),
            bodyMedium = base.bodyMedium.copy(fontFamily = LabType.Body, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.3.sp),
            labelLarge = base.labelLarge.copy(fontFamily = LabType.Body, fontSize = 16.sp, fontWeight = FontWeight.Bold),
        ),
        content = content,
    )
}
