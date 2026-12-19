package com.prayoglens.textbook

import com.prayoglens.contracts.ExperimentType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.math.abs

class QuestionParserTest {

    @TestFactory
    fun everyCorpusQuestionParsesToItsExpectedValues(): List<DynamicTest> = TextbookCorpus.cases.map { c ->
        DynamicTest.dynamicTest(c.id) {
            val p = QuestionParser.parse(c.text)
            assertEquals(c.status, p.status.name, "status for ${c.id}: notes=${p.notes}")
            assertEquals(c.experiment, p.experiment?.name, "experiment for ${c.id}")
            val got = p.knowns.associate { it.quantity.name to it.value }
            assertEquals(c.knowns.keys, got.keys, "known quantities for ${c.id}: ${p.knowns}")
            for ((k, v) in c.knowns) {
                assertTrue(abs(got.getValue(k) - v) <= 1e-4 * maxOf(1.0, abs(v)), "${c.id} $k: expected $v, got ${got[k]}")
            }
            assertEquals(c.goals, p.goals.map { it.name }, "goals for ${c.id}")
            p.knowns.forEach { assertTrue(it.source.isNotBlank(), "${c.id}: every value keeps the words it came from") }
        }
    }

    @Test
    fun unsupportedQuestionsSayWhatTheyAreAndNeverInventValues() {
        val p = QuestionParser.parse(TextbookCorpus.case("unsupported_projectile").text)
        assertEquals(ParseStatus.UNSUPPORTED, p.status)
        assertEquals("a projectile question", p.unsupportedTopic)
        assertTrue(p.knowns.isEmpty())
        assertTrue(p.notes.single().contains("ball-bounce and pendulum questions only"))
        assertEquals(0.0, p.confidence)
    }

    @Test
    fun ocrConfidenceScalesTheParseConfidenceAndAsksTheStudentToCheck() {
        val text = TextbookCorpus.case("bounce_height_third").text
        val clear = QuestionParser.parse(text, ocrConfidence = 0.95)
        val blurry = QuestionParser.parse(text, ocrConfidence = 0.4)
        assertFalse(clear.isLowConfidence)
        assertTrue(blurry.isLowConfidence)
        assertTrue(blurry.notes.any { it.contains("hard to read") })
        assertEquals(clear.knowns, blurry.knowns, "confidence changes the warning, never the numbers")
    }

    @Test
    fun unexplainedNumbersLowerConfidenceAndAreListedForTheStudent() {
        val p = QuestionParser.parse("A ball is dropped from a height of 2 m with e = 0.8 and 17 apples. Find the height after the first bounce.")
        assertEquals(ParseStatus.READY, p.status)
        assertTrue(p.unassignedNumbers.any { it.contains("17") }, p.unassignedNumbers.toString())
        assertTrue(p.confidence < 1.0)
        assertTrue(p.notes.any { it.contains("17") })
    }

    @Test
    fun studentEditsCompleteAQuestionAndCountAsConfirmed() {
        val p = QuestionParser.parse(TextbookCorpus.case("bounce_missing_e").text, ocrConfidence = 0.5)
        assertEquals(ParseStatus.NEEDS_VALUES, p.status)
        assertTrue(p.notes.any { it.contains("Coefficient of restitution") })
        val values = p.knowns.associate { it.quantity to it.value } + (Quantity.RESTITUTION to 0.7)
        val edited = QuestionParser.edit(p, ExperimentType.BALL_BOUNCE, values, p.goals)
        assertEquals(ParseStatus.READY, edited.status)
        assertEquals("entered by you", edited.knowns.first { it.quantity == Quantity.RESTITUTION }.source)
        assertFalse(edited.isLowConfidence, "typed values are confirmed by the student")
    }

    @Test
    fun editsRejectImpossibleValuesAndOtherExperimentsQuantities() {
        val p = QuestionParser.parse(TextbookCorpus.case("bounce_missing_e").text)
        val edited = QuestionParser.edit(
            p, ExperimentType.BALL_BOUNCE,
            mapOf(Quantity.DROP_HEIGHT to 4.0, Quantity.RESTITUTION to 1.4, Quantity.LENGTH to 1.0),
            listOf(Goal.HEIGHT_AFTER_BOUNCES, Goal.PERIOD),
        )
        assertNull(edited.value(Quantity.RESTITUTION), "e > 1 is not a real bounce")
        assertNull(edited.value(Quantity.LENGTH))
        assertEquals(listOf(Goal.HEIGHT_AFTER_BOUNCES), edited.goals)
        assertEquals(ParseStatus.NEEDS_VALUES, edited.status)
    }

    @Test
    fun normalizationFixesCommonOcrSlips() {
        assertEquals("dropped from 10 m, e = 0.75 at 30°", QuestionParser.normalize("dropped  from 1O m,\ne = O.75 at 30o"))
        assertEquals("g = 9.8 m/s^2", QuestionParser.normalize("g = 9,8 m/s²"))
        assertEquals("rebounds to 2.0 m", QuestionParser.normalize("rebo-\nunds to 2.O m"))
    }

    @Test
    fun percentagesOfHeightSpeedAndEnergyBecomeRestitution() {
        fun e(t: String) = QuestionParser.parse("A ball dropped from 2 m $t. Find the height after 2 bounces.").value(Quantity.RESTITUTION)
        assertEquals(0.8, e("rebounds to 64% of its height")!!, 1e-9)
        assertEquals(0.9, e("loses 10% of its speed at each impact")!!, 1e-9)
        assertEquals(0.8, e("loses 36 percent of its energy on every bounce")!!, 1e-9)
        assertEquals(kotlin.math.sqrt(0.5), e("rises to half its height")!!, 1e-9)
    }

    @Test
    fun frequencyAndHalfLifeAreConvertedWithTheirWorkingShown() {
        val f = QuestionParser.parse("A simple pendulum oscillates at 0.5 Hz. Find its length.")
        assertEquals(2.0, f.value(Quantity.PERIOD)!!, 1e-9)
        assertTrue(f.knowns.first { it.quantity == Quantity.PERIOD }.source.contains("T = 2.00 s"))
        assertEquals(listOf(Goal.LENGTH), f.goals)

        val h = QuestionParser.parse("A pendulum of length 1 m is released from 8°. Its amplitude falls to half in 30 s. Find the amplitude after 60 s.")
        assertEquals(kotlin.math.ln(2.0) / 30.0, h.value(Quantity.DAMPING_GAMMA)!!, 1e-9)
        assertEquals(60.0, h.value(Quantity.ELAPSED_TIME)!!, 1e-9)
        assertEquals(listOf(Goal.AMPLITUDE_AFTER_TIME), h.goals)
    }

    @Test
    fun unclearGoalStillKeepsTheValuesForTheTutorPath() {
        val p = QuestionParser.parse("A simple pendulum has a string of length 80 cm and swings from 12°.")
        assertEquals(ExperimentType.DAMPED_PENDULUM, p.experiment)
        assertEquals(ParseStatus.NEEDS_VALUES, p.status)
        assertTrue(p.goals.isEmpty())
        assertEquals(0.8, p.value(Quantity.LENGTH)!!, 1e-9)
        assertNotNull(p.notes.firstOrNull { it.contains("could not tell exactly what the question asks") })
    }
}
