package com.prayoglens.predict

import com.prayoglens.predict.sensors.ComplementaryGravityFilter
import com.prayoglens.predict.sensors.Horizon
import com.prayoglens.predict.sensors.HorizonMath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.cos
import kotlin.math.sin

class HorizonMathTest {

    private val g = 9.81f

    /** Accelerometer "up" reading for a portrait phone rolled clockwise by [rollDeg] (screen vertical). */
    private fun upForRoll(rollDeg: Double): FloatArray {
        val r = Math.toRadians(rollDeg)
        return floatArrayOf((-sin(r) * g).toFloat(), (cos(r) * g).toFloat(), 0f)
    }

    @Test
    fun uprightPhoneIsLevel() {
        val h = HorizonMath.fromUpVector(0f, g, 0f)
        assertEquals(0f, h.rollDeg, 1e-4f)
        assertEquals(0f, h.pitchDeg, 1e-4f)
        assertFalse(h.isTilted)
    }

    @ParameterizedTest
    @ValueSource(doubles = [-30.0, -12.5, -5.0, 5.0, 11.9, 45.0])
    fun rollMatchesTheRotation(roll: Double) {
        val u = upForRoll(roll)
        assertEquals(roll.toFloat(), HorizonMath.fromUpVector(u[0], u[1], u[2]).rollDeg, 1e-3f)
    }

    @Test
    fun pitchFromLeaningBackAndFlat() {
        assertEquals(90f, HorizonMath.fromUpVector(0f, 0f, g).pitchDeg, 1e-3f)
        val r = Math.toRadians(20.0)
        val leaning = HorizonMath.fromUpVector(0f, (cos(r) * g).toFloat(), (sin(r) * g).toFloat())
        assertEquals(20f, leaning.pitchDeg, 1e-3f)
        assertEquals(0f, leaning.rollDeg, 1e-3f)
    }

    @Test
    fun tiltWarningAtTwelveDegrees() {
        assertFalse(Horizon(11.9f, 0f).isTilted)
        assertTrue(Horizon(12.1f, 0f).isTilted)
        assertTrue(Horizon(0f, -12.1f).isTilted)
        assertFalse(Horizon(-12f, 12f).isTilted)
    }

    @Test
    fun levelingMatrixSendsTrueDownToScreenDown() {
        val roll = 17f
        val r = Math.toRadians(roll.toDouble())
        val cx = 540f
        val cy = 960f
        val m = HorizonMath.levelingMatrix(roll, cx, cy)
        // A point 100 px along true "down" from the center (on the tilted screen).
        val px = cx + (100 * sin(r)).toFloat()
        val py = cy + (100 * cos(r)).toFloat()
        val (lx, ly) = HorizonMath.apply(m, px, py)
        assertEquals(cx, lx, 1e-2f)
        assertEquals(cy + 100f, ly, 1e-2f)
        // The rotation center is fixed.
        val (ox, oy) = HorizonMath.apply(m, cx, cy)
        assertEquals(cx, ox, 1e-3f)
        assertEquals(cy, oy, 1e-3f)
    }

    @Test
    fun overlayRotationUndoesLeveling() {
        val h = Horizon(rollDeg = 9f, pitchDeg = 0f)
        val level = HorizonMath.levelingMatrix(h.rollDeg, 0f, 0f)
        // Compose rotate(θ) in y-down coordinates is the matrix [[cos, -sin], [sin, cos]] at θ.
        val back = HorizonMath.levelingMatrix(h.overlayRotationDeg, 0f, 0f)
        val (x1, y1) = HorizonMath.apply(level, 3f, 7f)
        val (x2, y2) = HorizonMath.apply(back, x1, y1)
        assertEquals(3f, x2, 1e-4f)
        assertEquals(7f, y2, 1e-4f)
    }

    @Test
    fun complementaryFilterSettlesOnGravityWhenStill() {
        val f = ComplementaryGravityFilter()
        val u = upForRoll(10.0)
        var up = floatArrayOf()
        repeat(500) { up = f.update(u[0], u[1], u[2], 0f, 0f, 0f, 0.01f) }
        assertEquals(10f, HorizonMath.fromUpVector(up[0], up[1], up[2]).rollDeg, 0.05f)
    }

    @Test
    fun gyroscopeTracksFastRotationAndAccelCorrectsDrift() {
        val f = ComplementaryGravityFilter(alpha = 1f) // gyro only
        f.update(0f, g, 0f, 0f, 0f, 0f, 0f)
        // Rotate the phone clockwise (negative z rate) by 30° over 1 s.
        val w = Math.toRadians(-30.0).toFloat()
        var up = floatArrayOf()
        repeat(1000) { up = f.update(0f, g, 0f, 0f, 0f, w, 0.001f) }
        assertEquals(30f, HorizonMath.fromUpVector(up[0], up[1], up[2]).rollDeg, 0.3f)

        // With blending, a biased gyro cannot drift away from what the accelerometer says.
        val blended = ComplementaryGravityFilter(alpha = 0.98f)
        repeat(3000) { up = blended.update(0f, g, 0f, 0f, 0f, 0.05f, 0.01f) }
        assertEquals(0f, HorizonMath.fromUpVector(up[0], up[1], up[2]).rollDeg, 1.5f)
    }
}
