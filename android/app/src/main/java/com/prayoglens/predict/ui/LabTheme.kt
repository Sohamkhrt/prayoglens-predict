package com.prayoglens.predict.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * High-contrast dark lab palette. The three curve colors are colorblind-safe against each other
 * (amber / cyan / light violet differ in luminance as well as hue) and every curve also has its
 * own stroke pattern, so color is never the only cue.
 */
object LabColors {
    val Background = Color(0xFF0A0E13)
    val Surface = Color(0xFF131B24)
    val SurfaceRaised = Color(0xFF1B2631)
    val Grid = Color(0xFF2A3A49)
    val Text = Color(0xFFF2F5F8)
    val TextMuted = Color(0xFFB4C0CC)

    /** Student prediction — dashed. */
    val Prediction = Color(0xFFFFB000)
    /** Measured path — solid, with impact ripples. */
    val Measured = Color(0xFF22D3EE)
    /** Textbook ideal ghost — dotted. */
    val Ideal = Color(0xFFD8CCFF)

    val Warning = Color(0xFFFFD166)
}

/** Sans for reading, monospace for telemetry numbers. */
object LabType {
    val Body = FontFamily.SansSerif
    val Telemetry = FontFamily.Monospace

    val telemetry = TextStyle(fontFamily = Telemetry, fontSize = 15.sp, color = LabColors.Text)
}

@Composable
fun LabTheme(content: @Composable () -> Unit) {
    val base = Typography()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = LabColors.Measured,
            onPrimary = Color(0xFF001F26),
            secondary = LabColors.Prediction,
            onSecondary = Color(0xFF2A1C00),
            // Selected chips: amber-tinted, matching the prediction color.
            secondaryContainer = Color(0xFF3D2C00),
            onSecondaryContainer = LabColors.Prediction,
            tertiary = LabColors.Ideal,
            background = LabColors.Background,
            onBackground = LabColors.Text,
            surface = LabColors.Surface,
            onSurface = LabColors.Text,
            surfaceVariant = LabColors.SurfaceRaised,
            onSurfaceVariant = LabColors.TextMuted,
        ),
        typography = base.copy(
            headlineMedium = base.headlineMedium.copy(fontFamily = LabType.Body, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
            titleLarge = base.titleLarge.copy(fontFamily = LabType.Body, fontWeight = FontWeight.SemiBold),
            titleMedium = base.titleMedium.copy(fontFamily = LabType.Body, fontWeight = FontWeight.SemiBold),
            bodyLarge = base.bodyLarge.copy(fontFamily = LabType.Body, fontSize = 17.sp, lineHeight = 25.sp, letterSpacing = 0.3.sp),
            bodyMedium = base.bodyMedium.copy(fontFamily = LabType.Body, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.3.sp),
            labelLarge = base.labelLarge.copy(fontFamily = LabType.Body, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
}
