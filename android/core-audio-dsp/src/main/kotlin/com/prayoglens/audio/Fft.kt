package com.prayoglens.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** In-place iterative radix-2 FFT with precomputed twiddles and a Hann window. */
class Fft(val size: Int) {
    init {
        require(size >= 2 && size and (size - 1) == 0) { "FFT size must be a power of two" }
    }

    private val cosTable = DoubleArray(size / 2) { cos(2.0 * PI * it / size) }
    private val sinTable = DoubleArray(size / 2) { -sin(2.0 * PI * it / size) }
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)

    /** Periodic Hann window. */
    val window: DoubleArray = DoubleArray(size) { 0.5 - 0.5 * cos(2.0 * PI * it / size) }

    /**
     * Magnitude spectrum (bins 0..size/2) of [frame] after windowing, written into [out].
     * [frame] must hold exactly [size] samples.
     */
    fun magnitudes(frame: DoubleArray, out: DoubleArray) {
        require(frame.size == size && out.size == size / 2 + 1)
        for (i in 0 until size) {
            re[i] = frame[i] * window[i]
            im[i] = 0.0
        }
        transform()
        for (k in 0..size / 2) out[k] = hypot(re[k], im[k])
    }

    private fun transform() {
        // Bit reversal.
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var start = 0
            while (start < size) {
                for (k in 0 until half) {
                    val wr = cosTable[k * step]
                    val wi = sinTable[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += len
            }
            len = len shl 1
        }
    }
}
