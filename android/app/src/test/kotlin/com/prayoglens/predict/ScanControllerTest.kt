package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.predict.scan.OcrLines
import com.prayoglens.predict.scan.OcrResult
import com.prayoglens.predict.scan.QuestionReader
import com.prayoglens.predict.scan.ScanController
import com.prayoglens.predict.scan.ScanImage
import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachReply
import com.prayoglens.slm.GuardedCoach
import com.prayoglens.textbook.Goal
import com.prayoglens.textbook.ParseStatus
import com.prayoglens.textbook.Quantity
import com.prayoglens.textbook.SolutionMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScanControllerTest {

    private object Photo : ScanImage

    private class FakeReader(private val result: () -> OcrResult, private val events: MutableList<String>) : QuestionReader {
        var closed = false
        override suspend fun read(image: ScanImage): OcrResult { events += "ocr"; return result() }
        override fun close() { closed = true; events += "ocr-closed" }
    }

    private class Harness(scope: TestScope, ocr: () -> OcrResult) {
        val events = mutableListOf<String>()
        val readers = mutableListOf<FakeReader>()
        val payloads = mutableListOf<SocraticPromptPayload>()
        private val guarded = GuardedCoach(model = null)
        lateinit var controller: ScanController
        init {
            controller = ScanController(
                scope = scope,
                readerFactory = { FakeReader(ocr, events).also { readers += it } },
                coach = { p ->
                    events += "coach(readerOpen=${controller.readerOpen})"
                    payloads += p
                    guarded.coach(p, CoachLanguage.ENGLISH)
                },
                computeDispatcher = StandardTestDispatcher(scope.testScheduler),
            )
        }
    }

    private val bounceText = "A ball is dropped from a height of 2 m. If the coefficient of restitution is 0.8, find the height to which it rises after the third bounce."

    @Test
    fun confidentPhotoOfAKnownTypeIsSolvedAtOnceAndOcrClosesBeforeTheCoach() = runTest {
        val h = Harness(this) { OcrResult(bounceText, 0.93) }
        h.controller.open()
        h.controller.readPhoto(Photo)
        advanceUntilIdle()
        val s = h.controller.state.value
        assertEquals(ScanStage.SOLVED, s.stage)
        assertEquals(SolutionMode.MATCHED, s.solution!!.mode)
        assertEquals(0.524288, s.solution!!.answers.single().value, 1e-9)
        assertEquals(listOf("ocr", "ocr-closed", "coach(readerOpen=false)"), h.events)
        assertTrue(h.readers.single().closed)
        val reply: CoachReply = s.coach!!
        assertTrue(reply.text.startsWith("Intuition says"), reply.text)
        assertEquals("Grounded template coach — model file not installed yet", reply.badge)
    }

    @Test
    fun blurryPhotoStopsForReviewAndTheStudentsEditsUnlockTheAnswer() = runTest {
        val h = Harness(this) { OcrResult(bounceText.replace("0.8", "O.B"), 0.41) }
        h.controller.readPhoto(Photo)
        advanceUntilIdle()
        var s = h.controller.state.value
        assertEquals(ScanStage.REVIEW, s.stage, "a low-confidence read is never auto-solved")
        assertTrue(s.parsed!!.isLowConfidence)
        assertTrue(s.parsed!!.notes.any { it.contains("hard to read") })
        assertTrue(h.payloads.isEmpty())

        h.controller.setField(Quantity.RESTITUTION, "0.8")
        s = h.controller.state.value
        assertEquals(ParseStatus.READY, s.parsed!!.status)
        assertFalse(s.parsed!!.isLowConfidence, "values the student typed count as confirmed")
        h.controller.solve()
        advanceUntilIdle()
        s = h.controller.state.value
        assertEquals(ScanStage.SOLVED, s.stage)
        assertEquals(0.524288, s.solution!!.answers.single().value, 1e-9)
    }

    @Test
    fun unsupportedQuestionIsNamedHonestlyAndCannotBeSolved() = runTest {
        val h = Harness(this) { OcrResult("A projectile is thrown at an angle of 30° with a speed of 20 m/s. Find its horizontal range.", 0.9) }
        h.controller.readPhoto(Photo)
        advanceUntilIdle()
        val s = h.controller.state.value
        assertEquals(ScanStage.REVIEW, s.stage)
        assertTrue(s.message!!.contains("projectile"))
        assertFalse(s.canSolve)
        h.controller.solve()
        advanceUntilIdle()
        assertEquals(ScanStage.REVIEW, h.controller.state.value.stage)
    }

    @Test
    fun recognizerFailureFallsBackToTypingAndStillClosesTheRecognizer() = runTest {
        val h = Harness(this) { throw IllegalStateException("decoder") }
        h.controller.readPhoto(Photo)
        advanceUntilIdle()
        val s = h.controller.state.value
        assertEquals(ScanStage.REVIEW, s.stage)
        assertTrue(s.message!!.contains("type the question"))
        assertTrue(h.readers.single().closed)
        assertFalse(h.controller.readerOpen)
    }

    @Test
    fun typedQuestionWithoutAClearGoalGoesToTheTutorPath() = runTest {
        val h = Harness(this) { error("no photo") }
        h.controller.submitText("A simple pendulum has a string of length 80 cm and swings from 12°.")
        advanceUntilIdle()
        assertEquals(ScanStage.REVIEW, h.controller.state.value.stage)
        assertTrue(h.controller.state.value.canSolve)
        h.controller.solve()
        advanceUntilIdle()
        val s = h.controller.state.value
        assertEquals(ScanStage.SOLVED, s.stage)
        assertEquals(SolutionMode.TUTOR, s.solution!!.mode)
        assertTrue(h.readers.isEmpty(), "typing never opens the recognizer")

        h.controller.toggleGoal(Goal.PERIOD)
        assertEquals(ScanStage.REVIEW, h.controller.state.value.stage)
        h.controller.solve()
        advanceUntilIdle()
        assertEquals(SolutionMode.MATCHED, h.controller.state.value.solution!!.mode)
    }

    @Test
    fun switchingExperimentDropsTheOtherExperimentsGoalsAndBackWalksTheStages() = runTest {
        val h = Harness(this) { error("no photo") }
        h.controller.open()
        h.controller.submitText(bounceText)
        advanceUntilIdle()
        assertEquals(ScanStage.SOLVED, h.controller.state.value.stage)
        h.controller.back()
        assertEquals(ScanStage.REVIEW, h.controller.state.value.stage)
        assertNull(h.controller.state.value.solution)
        h.controller.setExperiment(ExperimentType.DAMPED_PENDULUM)
        assertTrue(h.controller.state.value.goals.isEmpty())
        assertFalse(h.controller.state.value.canSolve, "no pendulum length yet")
        h.controller.back()
        assertEquals(ScanStage.START, h.controller.state.value.stage)
        h.controller.back()
        assertEquals(ScanStage.CLOSED, h.controller.state.value.stage)
    }

    @Test
    fun ocrConfidenceIsTheCharacterWeightedMeanOfLines() {
        val r = OcrLines.combine(listOf("A ball is dropped" to 0.9, "2 m" to 0.3))
        assertEquals("A ball is dropped\n2 m", r.text)
        assertEquals((17 * 0.9 + 3 * 0.3) / 20, r.confidence, 1e-12)
        assertEquals(0.0, OcrLines.combine(emptyList()).confidence)
    }

    @Test
    fun fieldTextShowsValuesWithoutFloatingPointNoise() {
        assertEquals("0.8", ScanController.fieldText(0.8))
        assertEquals("2", ScanController.fieldText(2.0))
        assertEquals("0.866025", ScanController.fieldText(0.8660254))
    }
}
