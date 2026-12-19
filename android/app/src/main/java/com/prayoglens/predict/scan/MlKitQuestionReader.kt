package com.prayoglens.predict.scan

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A photo on this phone (the system camera's output, or one picked from the gallery). */
data class UriScanImage(val uri: Uri) : ScanImage

/**
 * ML Kit text recognition with the Latin model bundled inside the APK (`com.google.mlkit:text-recognition`):
 * it runs fully on the device, needs no model download and no network. The app's manifest removes the
 * network permissions that ML Kit's telemetry library would add, so nothing can leave the phone.
 */
class MlKitQuestionReader(private val context: Context) : QuestionReader {

    private val recognizer: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override suspend fun read(image: ScanImage): OcrResult {
        require(image is UriScanImage) { "MlKitQuestionReader reads photos by Uri" }
        // fromFilePath applies the photo's EXIF rotation, so a sideways phone photo still reads upright.
        val input = InputImage.fromFilePath(context, image.uri)
        val text: Text = suspendCancellableCoroutine { cont ->
            recognizer.process(input)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        return toResult(text)
    }

    override fun close() = recognizer.close()

    companion object {
        /** Reading order (blocks top to bottom) and a character-weighted mean of the line confidences. */
        fun toResult(text: Text): OcrResult {
            val lines = text.textBlocks.sortedBy { it.boundingBox?.top ?: 0 }.flatMap { it.lines }
            return OcrLines.combine(lines.map { it.text to it.confidence.toDouble() })
        }
    }
}

/** Pure helper so the confidence maths is unit-tested without ML Kit. */
object OcrLines {
    fun combine(lines: List<Pair<String, Double>>): OcrResult {
        val text = lines.joinToString("\n") { it.first }
        val chars = lines.sumOf { it.first.length }
        val conf = if (chars == 0) 0.0 else lines.sumOf { (t, c) -> t.length * c.coerceIn(0.0, 1.0) } / chars
        return OcrResult(text, conf)
    }
}
