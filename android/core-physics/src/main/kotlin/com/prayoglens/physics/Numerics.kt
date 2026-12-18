package com.prayoglens.physics

import kotlin.math.abs
import kotlin.math.sqrt

/** Standard gravity used for textbook (ideal) curves. Measured g never comes from here. */
const val STANDARD_G: Double = 9.81

/** Official table-tennis ball diameter. */
const val PING_PONG_DIAMETER_M: Double = 0.040

/** Small, dependency-free numerics shared by the solvers. */
internal object Numerics {

    /** Solves A x = b by Gaussian elimination with partial pivoting. Returns null if singular. */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { r -> a[r].copyOf() }
        val v = b.copyOf()
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            if (abs(m[pivot][col]) < 1e-12) return null
            if (pivot != col) {
                val tmp = m[pivot]; m[pivot] = m[col]; m[col] = tmp
                val tv = v[pivot]; v[pivot] = v[col]; v[col] = tv
            }
            for (r in col + 1 until n) {
                val f = m[r][col] / m[col][col]
                if (f == 0.0) continue
                for (c in col until n) m[r][c] -= f * m[col][c]
                v[r] -= f * v[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = v[r]
            for (c in r + 1 until n) s -= m[r][c] * x[c]
            x[r] = s / m[r][r]
        }
        return if (x.all { it.isFinite() }) x else null
    }

    /** Ordinary least squares via the normal equations. [rows] are design-matrix rows. */
    fun leastSquares(rows: List<DoubleArray>, y: DoubleArray): DoubleArray? {
        if (rows.isEmpty()) return null
        val p = rows[0].size
        if (rows.size < p) return null
        val ata = Array(p) { DoubleArray(p) }
        val aty = DoubleArray(p)
        for ((i, row) in rows.withIndex()) {
            for (r in 0 until p) {
                aty[r] += row[r] * y[i]
                for (c in 0 until p) ata[r][c] += row[r] * row[c]
            }
        }
        return solve(ata, aty)
    }

    /** Coefficient of determination for predictions [fitted] of observations [y]. */
    fun rSquared(y: DoubleArray, fitted: DoubleArray): Double {
        if (y.size < 2) return 0.0
        val mean = y.average()
        var ssRes = 0.0
        var ssTot = 0.0
        for (i in y.indices) {
            ssRes += (y[i] - fitted[i]) * (y[i] - fitted[i])
            ssTot += (y[i] - mean) * (y[i] - mean)
        }
        if (ssTot <= 0.0) return if (ssRes <= 1e-18) 1.0 else 0.0
        return (1.0 - ssRes / ssTot).coerceIn(0.0, 1.0)
    }

    data class LineFit(val slope: Double, val intercept: Double, val rSquared: Double)

    /** y = slope * x + intercept. Needs at least two distinct x values. */
    fun linearFit(x: DoubleArray, y: DoubleArray): LineFit? {
        if (x.size < 2 || x.size != y.size) return null
        val mx = x.average()
        val my = y.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in x.indices) {
            sxx += (x[i] - mx) * (x[i] - mx)
            sxy += (x[i] - mx) * (y[i] - my)
        }
        if (sxx <= 0.0) return null
        val slope = sxy / sxx
        val intercept = my - slope * mx
        val fitted = DoubleArray(x.size) { slope * x[it] + intercept }
        return LineFit(slope, intercept, rSquared(y, fitted))
    }

    fun median(values: List<Double>): Double {
        require(values.isNotEmpty())
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else 0.5 * (s[mid - 1] + s[mid])
    }

    fun rmse(a: DoubleArray, b: DoubleArray): Double {
        require(a.size == b.size && a.isNotEmpty())
        var s = 0.0
        for (i in a.indices) s += (a[i] - b[i]) * (a[i] - b[i])
        return sqrt(s / a.size)
    }

    /** Linear interpolation of (xs, ys) at [x]; xs must be ascending. Clamps outside the range. */
    fun interpolate(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
        if (x <= xs.first()) return ys.first()
        if (x >= xs.last()) return ys.last()
        var lo = 0
        var hi = xs.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] <= x) lo = mid else hi = mid
        }
        val span = xs[hi] - xs[lo]
        if (span <= 0.0) return ys[lo]
        return ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / span
    }
}
