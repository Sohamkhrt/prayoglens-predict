package com.prayoglens.predict.sensors

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phone attitude relative to gravity, for a phone held upright in portrait facing the experiment.
 *
 * @property rollDeg in-screen rotation: angle between true "down" and the screen's down axis.
 *           Positive = true down points toward the screen's right (phone rolled clockwise).
 * @property pitchDeg forward/back lean: 0 when the screen is vertical, +90 when lying face-up.
 */
data class Horizon(val rollDeg: Float, val pitchDeg: Float) {
    /** Tilt warning threshold from the Part 3 spec. */
    val isTilted: Boolean get() = abs(rollDeg) > TILT_LIMIT_DEG || abs(pitchDeg) > TILT_LIMIT_DEG

    /**
     * Compose `rotate()` angle (clockwise-positive, y-down) that keeps a gravity-aligned overlay
     * upright on the tilted screen: the inverse of [HorizonMath.levelingMatrix].
     */
    val overlayRotationDeg: Float get() = -rollDeg

    companion object {
        const val TILT_LIMIT_DEG = 12f
        val LEVEL = Horizon(0f, 0f)
    }
}

/** Pure math behind [ImuHorizonStabilizer]; JVM-testable. */
object HorizonMath {

    /**
     * Attitude from the "up" vector in device coordinates (what an accelerometer reads at rest,
     * or row 3 of the rotation-vector matrix). Device axes: +x right, +y up the screen, +z out of the screen.
     */
    fun fromUpVector(ux: Float, uy: Float, uz: Float): Horizon {
        val inPlane = hypot(ux, uy)
        if (inPlane < 1e-6f && abs(uz) < 1e-6f) return Horizon.LEVEL
        // True down on screen (y-down screen coordinates) is (-ux, +uy) normalized.
        val roll = Math.toDegrees(atan2(-ux.toDouble(), uy.toDouble())).toFloat()
        val pitch = Math.toDegrees(atan2(uz.toDouble(), inPlane.toDouble())).toFloat()
        return Horizon(roll, pitch)
    }

    /**
     * 3×3 row-major homography (pure rotation about [cx], [cy]) that maps screen/camera pixels to
     * gravity-leveled pixels: true "down" becomes +y. Vision (Part 4) applies it to tracked points;
     * the overlay applies its inverse via [Horizon.overlayRotationDeg].
     */
    fun levelingMatrix(rollDeg: Float, cx: Float, cy: Float): FloatArray {
        val phi = Math.toRadians(rollDeg.toDouble())
        val c = cos(phi).toFloat()
        val s = sin(phi).toFloat()
        // p' = R (p - c) + c, with R = [[c, -s], [s, c]]
        val tx = cx - (c * cx - s * cy)
        val ty = cy - (s * cx + c * cy)
        return floatArrayOf(
            c, -s, tx,
            s, c, ty,
            0f, 0f, 1f,
        )
    }

    /** Applies a 3×3 row-major homography to (x, y). */
    fun apply(m: FloatArray, x: Float, y: Float): Pair<Float, Float> {
        require(m.size == 9)
        val w = m[6] * x + m[7] * y + m[8]
        return ((m[0] * x + m[1] * y + m[2]) / w) to ((m[3] * x + m[4] * y + m[5]) / w)
    }
}

/**
 * Fallback attitude filter when `TYPE_ROTATION_VECTOR` is missing: integrates the gyroscope for
 * smooth short-term motion and pulls toward the accelerometer to cancel drift.
 *
 * up ← normalize(α · (up + (up × ω)·dt) + (1 − α) · â)
 */
class ComplementaryGravityFilter(private val alpha: Float = 0.98f) {
    init {
        require(alpha in 0f..1f)
    }

    private var ux = 0f
    private var uy = 1f
    private var uz = 0f
    private var initialized = false

    /** Accelerometer reading (m/s²) seeds or corrects the estimate. Returns the up vector. */
    fun update(ax: Float, ay: Float, az: Float, gx: Float, gy: Float, gz: Float, dtSec: Float): FloatArray {
        val an = sqrt(ax * ax + ay * ay + az * az)
        if (!initialized) {
            if (an > 1e-3f) {
                ux = ax / an; uy = ay / an; uz = az / an
                initialized = true
            }
            return floatArrayOf(ux, uy, uz)
        }
        // Gravity is fixed in the world, so in the device frame du/dt = u × ω.
        val dt = dtSec.coerceIn(0f, 0.1f)
        var px = ux + (uy * gz - uz * gy) * dt
        var py = uy + (uz * gx - ux * gz) * dt
        var pz = uz + (ux * gy - uy * gx) * dt
        if (an > 1e-3f) {
            px = alpha * px + (1 - alpha) * ax / an
            py = alpha * py + (1 - alpha) * ay / an
            pz = alpha * pz + (1 - alpha) * az / an
        }
        val n = sqrt(px * px + py * py + pz * pz)
        if (n > 1e-6f) {
            ux = px / n; uy = py / n; uz = pz / n
        }
        return floatArrayOf(ux, uy, uz)
    }

    fun reset() {
        ux = 0f; uy = 1f; uz = 0f
        initialized = false
    }
}
