package com.prayoglens.predict.vision

/**
 * Coordinate helpers between the three spaces a live run touches:
 * - buffer: the camera frame as delivered (sensor orientation);
 * - upright: the frame rotated by CameraX `rotationDegrees` so +y is the screen's down;
 * - view: the full-screen preview, which shows the upright frame scaled with FILL_CENTER.
 */
object FrameGeometry {

    /** Size of the upright frame. */
    fun uprightSize(bufW: Int, bufH: Int, rotationDegrees: Int): Pair<Int, Int> =
        if (normalize(rotationDegrees) % 180 == 90) bufH to bufW else bufW to bufH

    /** Maps a buffer point to upright coordinates (continuous pixels, rotation clockwise). */
    fun toUpright(x: Double, y: Double, bufW: Int, bufH: Int, rotationDegrees: Int): Pair<Double, Double> =
        when (normalize(rotationDegrees)) {
            0 -> x to y
            90 -> (bufH - y) to x
            180 -> (bufW - x) to (bufH - y)
            270 -> y to (bufW - x)
            else -> throw IllegalArgumentException("rotation must be a multiple of 90, was $rotationDegrees")
        }

    private fun normalize(r: Int): Int = ((r % 360) + 360) % 360

    /** FILL_CENTER mapping between an upright image and the view that shows it. */
    class PreviewMapping(val viewW: Float, val viewH: Float, val imageW: Int, val imageH: Int) {
        val scale: Float = maxOf(viewW / imageW, viewH / imageH)
        private val offX = (viewW - imageW * scale) / 2f
        private val offY = (viewH - imageH * scale) / 2f

        fun toView(x: Double, y: Double): Pair<Float, Float> = (x.toFloat() * scale + offX) to (y.toFloat() * scale + offY)

        fun toImage(vx: Float, vy: Float): Pair<Double, Double> =
            ((vx - offX) / scale).toDouble() to ((vy - offY) / scale).toDouble()
    }
}
