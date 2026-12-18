package com.prayoglens.physics

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.GroundedFact
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.SocraticPromptPayload
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Turns a diagnosed [PhysicsResult] into the grounded, shame-free coach payload.
 *
 * Every number in the generated text is taken from a [GroundedFact], and every fact is either a
 * field of the result or a fixed arithmetic transform of one (e.g. heightRetainedPct = e² · 100).
 * Abstained results produce text with no digits at all.
 */
object SocraticPayloadBuilder {

    const val HEADLINE = "Your Intuition vs. Nature"

    val TONE_RULES: List<String> = listOf(
        "Never call the prediction wrong, bad or a failure; frame gaps as Intuition vs. Nature.",
        "Ask, don't tell: end with a question the student can test.",
        "Only say numbers listed in facts, using their display form.",
        "Keep each sentence under 25 words; plain language first, terms second.",
    )

    fun build(result: PhysicsResult): SocraticPromptPayload {
        val abstained = result.confidenceScore < 0.5 || result.measuredCurvePoints.isEmpty()
        if (abstained) return abstainPayload(result)

        val facts = factsOf(result)
        val f = facts.associateBy { it.key }
        fun d(key: String): String = f.getValue(key).display

        val (observation, questions, nextStep) = when (result.misconceptionCode) {
            MisconceptionCode.LINEAR_BOUNCE_DECAY -> Triple(
                "You expected each bounce to lose the same amount of height. Nature kept the same fraction instead: " +
                    "each bounce kept ${d("heightRetainedPct")} of the height before it, so ${d("energyLossPct")} of the energy left at every impact.",
                listOf(
                    "If every bounce keeps ${d("heightRetainedPct")} of the last height, what happens to the gaps between bounces?",
                    "Where could the missing energy go when the ball squashes against the floor?",
                ),
                "Drop again and tap your guess for the third bounce using a fraction of the second one.",
            )
            MisconceptionCode.ENERGY_CONSERVATION_ASSUMED -> Triple(
                "You expected the ball to climb back almost to where it started. Nature measured a restitution of ${d("restitutionE")}, " +
                    "so ${d("energyLossPct")} of the energy left at each impact.",
                listOf(
                    "What did you hear at each bounce, and what does that sound need to be made?",
                    "Would a softer floor keep more or less of the energy?",
                ),
                "Try the same drop on a different surface and predict which one keeps more height.",
            )
            MisconceptionCode.MASS_FALL_FALLACY -> Triple(
                "You guessed a heavier object would move faster. In this run gravity measured ${gravityPhrase(f)} " +
                    "and that pull speeds up light and heavy objects by the same amount.",
                listOf(
                    "If gravity pulls twice as hard on a ball that is twice as heavy, what happens to how fast it speeds up?",
                    "What would you need to change, other than mass, to make it fall faster?",
                ),
                "Repeat the run with a heavier object of the same size and compare the timing.",
            )
            MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN -> Triple(
                "You released the pendulum from ${d("releaseAngleDeg")}. The textbook formula predicts a swing of ${d("periodIdealSec")}, " +
                    "but nature took ${d("periodMeasuredSec")}, ${d("periodDeviationPct")} longer. The formula assumes small angles.",
                listOf(
                    "Why might a wide swing take a little longer than the formula says?",
                    "What release angle would make the formula and nature agree more closely?",
                ),
                "Release again from below fifteen degrees and predict whether the gap shrinks.",
            )
            MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION -> Triple(
                "You expected every swing to stay the same size. Nature's swings shrank steadily: " +
                    "the damping rate was ${d("dampingGamma")} per second.",
                listOf(
                    "What pushes back on the badge as it moves through the air?",
                    "If you made the lanyard heavier but kept its shape, would the swings shrink faster or slower?",
                ),
                "Watch ten swings and predict how big the tenth one will be before you release.",
            )
            MisconceptionCode.ACCURATE_INTUITION -> Triple(
                when (result.experimentType) {
                    ExperimentType.BALL_BOUNCE ->
                        "Your prediction tracked nature closely. The ball kept a restitution of ${d("restitutionE")}, losing ${d("energyLossPct")} of its energy per bounce."
                    ExperimentType.DAMPED_PENDULUM ->
                        "Your prediction tracked nature closely. The swing took ${d("periodMeasuredSec")} and shrank at ${d("dampingGamma")} per second."
                },
                listOf(
                    "What single change to the setup do you think would surprise your intuition most?",
                    "Can you explain the shape of your curve to a friend in one sentence?",
                ),
                "Change one thing, such as the surface, height or angle, and predict before you test.",
            )
            MisconceptionCode.INSUFFICIENT_DATA -> Triple(
                "Here is what nature did in this run. Draw your prediction first next time so we can compare.",
                listOf("What shape do you think the curve will have before you watch it?"),
                "Sketch your prediction, then run the experiment again.",
            )
        }

        return SocraticPromptPayload(
            experimentType = result.experimentType,
            misconceptionCode = result.misconceptionCode,
            confidenceScore = result.confidenceScore,
            headline = HEADLINE,
            observation = observation,
            socraticQuestions = questions,
            nextStep = nextStep,
            facts = facts,
            toneRules = TONE_RULES,
        )
    }

    /** The whitelist of speakable numbers for [result]. */
    fun factsOf(result: PhysicsResult): List<GroundedFact> {
        val facts = mutableListOf<GroundedFact>()
        result.gMeasured?.let { facts += GroundedFact("gMeasured", it, "m/s²", fmt(it, 2) + " m/s²") }
        result.restitutionE?.let { e ->
            facts += GroundedFact("restitutionE", e, "", fmt(e, 2))
            facts += GroundedFact("heightRetainedPct", e * e * 100.0, "%", pct(e * e * 100.0))
        }
        result.energyLossPct?.let { facts += GroundedFact("energyLossPct", it, "%", pct(it)) }
        result.dampingGamma?.let { facts += GroundedFact("dampingGamma", it, "1/s", fmt(it, 3)) }
        result.releaseAngleDeg?.let { facts += GroundedFact("releaseAngleDeg", it, "°", "${it.roundToInt()}°") }
        result.periodMeasuredSec?.let { facts += GroundedFact("periodMeasuredSec", it, "s", fmt(it, 2) + " s") }
        result.periodIdealSec?.let { facts += GroundedFact("periodIdealSec", it, "s", fmt(it, 2) + " s") }
        val tm = result.periodMeasuredSec
        val ti = result.periodIdealSec
        if (tm != null && ti != null && ti > 0.0) {
            val dev = (tm / ti - 1.0) * 100.0
            facts += GroundedFact("periodDeviationPct", dev, "%", fmt(dev, 1) + "%")
        }
        return facts
    }

    private fun gravityPhrase(f: Map<String, GroundedFact>): String =
        f["gMeasured"]?.display ?: "the same pull for every object"

    private fun abstainPayload(result: PhysicsResult) = SocraticPromptPayload(
        experimentType = result.experimentType,
        misconceptionCode = MisconceptionCode.INSUFFICIENT_DATA,
        confidenceScore = result.confidenceScore,
        headline = HEADLINE,
        observation = "Nature was hard to see clearly this time, so we will not guess at numbers.",
        socraticQuestions = listOf("What could make the next run easier for the camera and microphone to follow?"),
        nextStep = "Try again with steady lighting, a quiet room and the whole motion inside the frame.",
        facts = emptyList(),
        toneRules = TONE_RULES,
    )

    private fun fmt(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)

    private fun pct(v: Double): String = "${v.roundToInt()}%"
}
