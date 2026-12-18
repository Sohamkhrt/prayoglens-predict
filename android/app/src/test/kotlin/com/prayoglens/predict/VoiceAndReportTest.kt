package com.prayoglens.predict

import android.speech.SpeechRecognizer
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.predict.report.ReportMath
import com.prayoglens.predict.voice.VoicePlanner
import com.prayoglens.slm.CoachLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class VoiceAndReportTest {

    @Test
    fun englishPrefersIndiaThenUsAndHindiUsesHiIn() {
        assertEquals(listOf("en-IN", "en-US"), VoicePlanner.ttsCandidates(CoachLanguage.ENGLISH).map { it.toLanguageTag() })
        assertEquals(listOf("hi-IN"), VoicePlanner.ttsCandidates(CoachLanguage.HINDI).map { it.toLanguageTag() })
        assertEquals("en-IN", VoicePlanner.recognizerTag(CoachLanguage.ENGLISH))
        assertEquals("hi-IN", VoicePlanner.recognizerTag(CoachLanguage.HINDI))
    }

    @Test
    fun voiceSelectionFallsBackAndEndsInTextWhenNoOfflinePackExists() {
        val onlyUs = { l: Locale -> l.toLanguageTag() == "en-US" }
        assertEquals("en-US", VoicePlanner.pick(CoachLanguage.ENGLISH, onlyUs)?.toLanguageTag())
        assertEquals("en-IN", VoicePlanner.pick(CoachLanguage.ENGLISH) { true }?.toLanguageTag())
        assertNull(VoicePlanner.pick(CoachLanguage.HINDI, onlyUs), "never read Hindi with an English voice")
        assertNull(VoicePlanner.pick(CoachLanguage.ENGLISH) { false })
    }

    @Test
    fun missingOfflinePackErrorsSendTheStudentToTyping() {
        assertTrue(VoicePlanner.isMissingPack(VoicePlanner.ERROR_LANGUAGE_UNAVAILABLE))
        assertTrue(VoicePlanner.isMissingPack(VoicePlanner.ERROR_LANGUAGE_NOT_SUPPORTED))
        assertTrue(VoicePlanner.isMissingPack(SpeechRecognizer.ERROR_NETWORK))
        assertFalse(VoicePlanner.isMissingPack(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(VoicePlanner.isMissingPack(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
    }

    @Test
    fun residualTableComparesPredictionWithMeasurementAtTenPoints() {
        val result = TestPayloads.bounceResult()
        val sketch = SketchPrediction(
            ExperimentType.BALL_BOUNCE,
            listOf(Point2D(0f, 1f), Point2D(1f, 0f)),
            emptyList(),
        )
        val rows = ReportMath.residualTable(sketch, result)
        assertEquals(10, rows.size)
        assertEquals(0.1, rows.first().t, 1e-9)
        assertEquals(1.0, rows.last().t, 1e-9)
        // t = 0.3 → measured 0.5, predicted 0.7 on the straight line → residual -0.2
        val r3 = rows[2]
        assertEquals(0.5, r3.measured, 1e-6)
        assertEquals(0.7, r3.predicted!!, 1e-6)
        assertEquals(-0.2, r3.residual!!, 1e-6)
        rows.forEach { assertEquals(it.measured - it.predicted!!, it.residual!!, 1e-9) }
        assertTrue(ReportMath.residualTable(null, result).all { it.predicted == null && it.residual == null })
    }

    @Test
    fun interpolationClampsAndHandlesEmptyCurves() {
        val pts = listOf(Point2D(0.2f, 1f), Point2D(0.6f, 0f))
        assertEquals(1.0, ReportMath.valueAt(pts, 0.0)!!, 1e-9)
        assertEquals(0.5, ReportMath.valueAt(pts, 0.4)!!, 1e-6)
        assertEquals(0.0, ReportMath.valueAt(pts, 1.0)!!, 1e-9)
        assertNull(ReportMath.valueAt(emptyList(), 0.5))
    }
}
