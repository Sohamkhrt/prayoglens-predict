package com.prayoglens.predict.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Downscales a question photo to one small JPEG for the vision-language model. A 12 MP photo decoded
 * in full is ~48 MB of pixels; the model only needs about [MAX_SIDE_PX] on the long side, so the decoder
 * subsamples while reading and the full-size bitmap never exists (RAM budget, CLAUDE.md rule 3).
 */
class ScanImageEncoder(private val context: Context) {
    fun jpeg(image: ScanImage, maxSidePx: Int = MAX_SIDE_PX): ByteArray? {
        val uri = (image as? UriScanImage)?.uri ?: return null
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val scaled = scaleDown(bmp, maxSidePx)
        return ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            out.toByteArray()
        }
    }

    private fun scaleDown(bmp: Bitmap, maxSide: Int): Bitmap {
        val longSide = max(bmp.width, bmp.height)
        if (longSide <= maxSide) return bmp
        val f = maxSide.toFloat() / longSide
        return Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
    }

    companion object {
        const val MAX_SIDE_PX = 896

        /** Largest power of two that keeps the long side at or above [maxSide]. */
        fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
            var s = 1
            val long = max(width, height)
            while (long / (s * 2) >= maxSide) s *= 2
            return s
        }
    }
}
