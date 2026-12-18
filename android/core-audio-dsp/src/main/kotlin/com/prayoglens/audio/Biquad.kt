package com.prayoglens.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Direct-form-I biquad (RBJ Audio EQ Cookbook coefficients). Pure Kotlin; stateful per instance.
 */
class Biquad private constructor(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x
        y2 = y1; y1 = y
        return y
    }

    fun reset() {
        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
    }

    companion object {
        /** 2nd-order high-pass; Q = 1/√2 gives a Butterworth response. */
        fun highPass(cutoffHz: Double, sampleRate: Int, q: Double = 0.7071067811865476): Biquad {
            require(cutoffHz > 0 && cutoffHz < sampleRate / 2.0) { "cutoff must be in (0, Nyquist)" }
            val w0 = 2.0 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2.0 * q)
            val cw = cos(w0)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = (1.0 + cw) / 2.0 / a0,
                b1 = -(1.0 + cw) / a0,
                b2 = (1.0 + cw) / 2.0 / a0,
                a1 = -2.0 * cw / a0,
                a2 = (1.0 - alpha) / a0,
            )
        }
    }
}
