package com.prayoglens.predict.report

import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.SocraticPromptPayload

/** Everything the one-page practical record shows. */
data class LabReportData(
    val result: PhysicsResult,
    val sketch: SketchPrediction?,
    val payload: SocraticPromptPayload?,
    /** Verified coach words to quote in the misconception summary; falls back to the payload. */
    val coachText: String?,
    val calibration: CalibrationLock?,
    val demoMode: Boolean,
    val dateText: String,
)

/** One column of the residual table (time fraction, prediction, measurement, difference, textbook). */
data class ResidualRow(val t: Double, val predicted: Double?, val measured: Double, val residual: Double?, val ideal: Double?)

object ReportMath {
    const val COLUMNS = 10

    /** Linear interpolation of a curve with ascending x; clamps outside its range. Null for an empty curve. */
    fun valueAt(points: List<Point2D>, x: Double): Double? {
        if (points.isEmpty()) return null
        val sorted = points.sortedBy { it.x }
        if (x <= sorted.first().x) return sorted.first().y.toDouble()
        if (x >= sorted.last().x) return sorted.last().y.toDouble()
        val i = sorted.indexOfLast { it.x <= x }
        val a = sorted[i]
        val b = sorted[i + 1]
        val f = (x - a.x) / (b.x - a.x).toDouble()
        return a.y + f * (b.y - a.y)
    }

    /** Residual = measured − predicted at t = 0.1 … 1.0 of the run. Prediction columns are null without a sketch. */
    fun residualTable(sketch: SketchPrediction?, result: PhysicsResult): List<ResidualRow> =
        (1..COLUMNS).mapNotNull { k ->
            val t = k / COLUMNS.toDouble()
            val measured = valueAt(result.measuredCurvePoints, t) ?: return@mapNotNull null
            val predicted = sketch?.let { valueAt(it.normalizedPoints, t) }
            ResidualRow(t, predicted, measured, predicted?.let { measured - it }, valueAt(result.idealCurvePoints, t))
        }
}
