package com.prayoglens.slm

import com.prayoglens.contracts.MisconceptionCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

class NumericHallucinationGuardrailTest {
    private val g = NumericHallucinationGuardrail()
    private val bounce = TestResults.bouncePayload // e = 0.78, energy loss 39.16%, kept 61%, g = 9.81

    @Test
    fun rejectsAHallucinatedEnergyLoss() {
        val v = g.check("Each impact threw away 55% energy loss, so the ball keeps less each time.", bounce)
        assertFalse(v.passed)
        assertEquals(listOf("55"), v.violations)
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, v.reason)
    }

    @Test
    fun acceptsAccurateParaphrases() {
        listOf(
            "About 39 percent of the energy left at each bounce.",
            "The ball's restitution was 0.78, so 39.2% of its energy was lost.",
            "It kept 61% of its height each time, and gravity measured 9.81 m/s².",
            "Roughly thirty nine percent of the energy was lost.",
            "Gravity came out near 9.8 metres per second squared.",
            "You expected a steady drop; nature kept a fraction instead.",
        ).forEach { text -> assertTrue(g.check(text, bounce).passed, text) }
    }

    @Test
    fun restitutionAsAPercentageOfSpeedIsAFixedTransform() {
        assertTrue(g.check("The ball rebounds with 78 percent of its impact speed.", bounce).passed)
    }

    @Test
    fun rejectsWrongValuesForEveryQuantity() {
        listOf(
            "The restitution was 0.9.",
            "Gravity measured 12 m/s².",
            "The ball kept 80% of its height.",
            "Thirty percent of the energy was lost.",
        ).forEach { text -> assertFalse(g.check(text, bounce).passed, text) }
    }

    @Test
    fun toleranceBoundaryIsTwoPercent() {
        // 39.16 × 1.02 = 39.94 ; 39.16 × 0.98 = 38.38
        assertTrue(g.check("About 39.9% of the energy left.", bounce).passed)
        assertTrue(g.check("About 38.4% of the energy left.", bounce).passed)
        assertFalse(g.check("About 40.2% of the energy left.", bounce).passed)
        assertFalse(g.check("About 38.0% of the energy left.", bounce).passed)
    }

    @Test
    fun unitsMustAgreeWithTheFact() {
        assertFalse(g.check("The ball turned through 0.78 degrees.", bounce).passed)
        assertFalse(g.check("The bounce took 39 seconds.", bounce).passed)
    }

    @Test
    fun readsDevanagariDigits() {
        assertTrue(g.check("हर टक्कर पर ३९% ऊर्जा निकल गई।", bounce).passed)
        assertFalse(g.check("हर टक्कर पर ५५% ऊर्जा निकल गई।", bounce).passed)
    }

    @Test
    fun numbersAlreadyInTheGroundedTextAreAllowed() {
        val p = TestResults.pendulumPayload // next step says "fifteen degrees"
        assertTrue(g.check("Release again below 15 degrees and compare.", p).passed)
        assertFalse(g.check("Release again below 5 degrees and compare.", p).passed)
    }

    @Test
    fun listMarkersAreNotNumericClaims() {
        assertTrue(g.check("1. Why did it lose energy?\n2) What did you hear?", bounce).passed)
    }

    @Test
    fun anAbstainedPayloadAllowsNoNumbers() {
        val p = TestResults.payload(TestResults.bounce(confidence = 0.2))
        assertTrue(p.facts.isEmpty())
        assertTrue(g.check("Nature was hard to see this time, so try again with steadier light.", p).passed)
        assertFalse(g.check("The restitution was about 0.78.", p).passed)
    }

    @Test
    fun shameFreeToneIsEnforced() {
        assertFalse(g.check("You failed to predict it.", bounce).passed)
        assertEquals(FallbackReason.TONE_CHECK_FAILED, g.check("Your guess was incorrect.", bounce).reason)
        assertFalse(g.check("आप असफल रहे।", bounce).passed)
        assertTrue(g.check("Nice thinking. Nature and your intuition differ here.", bounce).passed)
    }

    @Test
    fun parserHandlesFormats() {
        val c = NumericHallucinationGuardrail.parseClaims("e = 0.78, 1,000 samples, 39%, 1.76 s, 28°, 0,5 per second")
        assertEquals(listOf(0.78, 1000.0, 39.0, 1.76, 28.0, 0.5), c.map { it.value })
        assertEquals(
            listOf(NumberUnit.NONE, NumberUnit.NONE, NumberUnit.PERCENT, NumberUnit.TIME, NumberUnit.ANGLE, NumberUnit.RATE),
            c.map { it.unit },
        )
    }

    @ParameterizedTest
    @MethodSource("com.prayoglens.slm.GuardrailCases#cases")
    fun groundedTemplateTextAlwaysPassesItsOwnGuardrail(code: MisconceptionCode, language: CoachLanguage, index: Int) {
        val result = TestResults.allCases()[index]
        val payload = TestResults.payload(result)
        val text = GroundedDeterministicCoach().coach(payload, language).text
        val verdict = g.check(text, payload)
        assertTrue(verdict.passed, "${result.experimentType} $code $language: ${verdict.violations} in $text")
    }
}

object GuardrailCases {
    @JvmStatic
    fun cases(): List<org.junit.jupiter.params.provider.Arguments> =
        TestResults.allCases().withIndex().flatMap { (i, r) ->
            CoachLanguage.values().map { org.junit.jupiter.params.provider.Arguments.of(r.misconceptionCode, it, i) }
        }
}
