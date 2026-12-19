package com.prayoglens.textbook

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.GroundedFact
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.physics.BounceInput
import com.prayoglens.physics.BouncePhysicsSolver
import com.prayoglens.physics.PendulumInput
import com.prayoglens.physics.PendulumPhysicsSolver
import com.prayoglens.physics.SocraticPayloadBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** One number in a solution. [key] is machine-readable (and the guardrail fact key). */
data class SolvedValue(val key: String, val label: String, val value: Double, val unit: String) {
    val display: String get() = Fmt.withUnit(value, unit)
    fun fact() = GroundedFact(key, value, unit, display)
}

/** One line of worked solution: the formula, then the formula with numbers in it. */
data class SolutionStep(val title: String, val formula: String, val working: String)

/** Whether the answer came from a known problem type or from the open tutor path. */
enum class SolutionMode {
    /** A solved problem type matched: ready step-by-step answer. */
    MATCHED,
    /** No known type matched: every quantity the values allow is worked out and the tutor explains. */
    TUTOR,
}

/**
 * Result of re-running the app's own measurement solvers on a synthetic recording of the problem's
 * motion. [passed] is true when every compared number agrees within [TextbookSolver.CHECK_TOLERANCE].
 */
data class SolverCheck(val passed: Boolean, val lines: List<String>)

data class TextbookSolution(
    val experiment: ExperimentType,
    val mode: SolutionMode,
    val goals: List<Goal>,
    val givens: List<SolvedValue>,
    val answers: List<SolvedValue>,
    /** Other quantities that help the intuition (not asked for). */
    val extras: List<SolvedValue>,
    val steps: List<SolutionStep>,
    val assumptions: List<String>,
    /** This problem's motion, normalised like the lab's measured curve. */
    val curve: List<Point2D>,
    /** Textbook ghost: perfectly elastic bounce / undamped small-angle swing. */
    val idealCurve: List<Point2D>,
    /** Normalised times of bounce impacts (empty for a pendulum). */
    val impactXs: List<Float>,
    /** Real seconds that the curve's x = 0..1 spans. */
    val windowSec: Double,
    val bounce: BounceKinematics?,
    val pendulum: PendulumKinematics?,
    /** Apex heights h₀, h₁, h₂ … for the labelled diagram (bounce only). */
    val apexHeights: List<Double>,
    val trap: MisconceptionCode,
    val payload: SocraticPromptPayload,
    val check: SolverCheck,
)

/**
 * Solves a [ParsedQuestion] with closed-form textbook physics, then confirms the numbers by
 * running the lab's own measurement solvers ([BouncePhysicsSolver], [PendulumPhysicsSolver]) on a
 * synthetic recording of the same motion. The coach payload holds only the solution's numbers, so
 * the existing guardrail can verify anything a language model says about it.
 */
class TextbookSolver(
    private val bounceSolver: BouncePhysicsSolver = BouncePhysicsSolver(),
    private val pendulumSolver: PendulumPhysicsSolver = PendulumPhysicsSolver(),
) {

    /** Returns null when the experiment is unknown or there is nothing to compute yet. */
    fun solve(q: ParsedQuestion): TextbookSolution? {
        val type = q.experiment ?: return null
        val values = Derivation.closure(q.knowns)
        val assumptions = mutableListOf<String>()
        if (q.value(Quantity.GRAVITY) == null && Goal.GRAVITY !in q.goals) {
            assumptions += "g = ${Fmt.num(QuestionParser.DEFAULT_G)} m/s² (the question did not give it)."
        }
        values.values.mapNotNull { it.how }.forEach { assumptions += it }
        val solvable = q.goals.filter { g -> QuestionParser.missingFor(g, q.knowns, values.keys).isEmpty() }
        val mode = if (solvable.isNotEmpty() && solvable.size == q.goals.size) SolutionMode.MATCHED else SolutionMode.TUTOR
        return when (type) {
            ExperimentType.BALL_BOUNCE -> solveBounce(q, values, solvable, mode, assumptions)
            ExperimentType.DAMPED_PENDULUM -> solvePendulum(q, values, solvable, mode, assumptions)
        }
    }

    // ------------------------------------------------------------------ bounce

    private fun solveBounce(
        q: ParsedQuestion, v: Map<Quantity, Derived>, goals: List<Goal>, mode: SolutionMode, assumptions: MutableList<String>,
    ): TextbookSolution? {
        val h0 = v[Quantity.DROP_HEIGHT]?.value ?: return null
        val e = v[Quantity.RESTITUTION]?.value
        val g = v.getValue(Quantity.GRAVITY).value
        val givens = givensOf(q)
        val answers = mutableListOf<SolvedValue>()
        val extras = mutableListOf<SolvedValue>()
        val steps = mutableListOf<SolutionStep>()
        fun ans(goal: Goal, s: SolvedValue) { if (goal in goals) answers += s else extras += s }

        val v0 = sqrt(2 * g * h0)
        val t0 = sqrt(2 * h0 / g)
        ans(Goal.IMPACT_SPEED, SolvedValue("impactSpeed", "Speed just before the first impact", v0, "m/s"))
        if (Goal.IMPACT_SPEED in goals) {
            steps += SolutionStep("Speed at impact", "v = √(2gh₀)", "v = √(2 × ${Fmt.num(g)} × ${Fmt.num(h0)}) = ${Fmt.withUnit(v0, "m/s")}")
        }
        if (e == null) {
            return finishTutorless(q, ExperimentType.BALL_BOUNCE, givens, answers, extras, steps, assumptions, goals, mode, h0)
        }
        if (Goal.IMPACT_SPEED in goals) {
            answers += SolvedValue("reboundSpeed", "Speed just after the first impact", e * v0, "m/s")
            steps += SolutionStep("Speed after impact", "v₁ = e·v", "v₁ = ${Fmt.num(e)} × ${Fmt.num(v0)} = ${Fmt.withUnit(e * v0, "m/s")}")
        }
        val h1Given = q.value(Quantity.REBOUND_HEIGHT)
        ans(Goal.RESTITUTION, SolvedValue("restitutionE", "Coefficient of restitution e", e, ""))
        if (Goal.RESTITUTION in goals) {
            steps += if (h1Given != null) {
                SolutionStep("Restitution from the two heights", "e = √(h₁ / h₀)", "e = √(${Fmt.num(h1Given)} / ${Fmt.num(h0)}) = ${Fmt.num(e)}")
            } else {
                SolutionStep("Restitution", "e is given (or read from the percentage)", "e = ${Fmt.num(e)}")
            }
        }
        val kept = e * e * 100
        ans(Goal.ENERGY_LOSS, SolvedValue("energyLossPct", "Energy lost per bounce", 100 - kept, "%"))
        extras += SolvedValue("heightRetainedPct", "Height kept per bounce", kept, "%")
        if (Goal.ENERGY_LOSS in goals) {
            steps += SolutionStep("Energy lost per bounce", "loss = (1 − e²) × 100%", "loss = (1 − ${Fmt.num(e)}²) × 100% = ${Fmt.withUnit(100 - kept, "%")}")
        }
        val n = (v[Quantity.BOUNCE_COUNT]?.value ?: if (Goal.HEIGHT_AFTER_BOUNCES in goals) 1.0 else 3.0).toInt()
        if (Goal.HEIGHT_AFTER_BOUNCES in goals && q.value(Quantity.BOUNCE_COUNT) == null) {
            assumptions += "The question did not say which bounce, so this is the first bounce (n = 1)."
        }
        val hn = h0 * e.pow(2 * n)
        ans(Goal.HEIGHT_AFTER_BOUNCES, SolvedValue("heightAfterN", "Height after bounce $n", hn, "m"))
        if (Goal.HEIGHT_AFTER_BOUNCES in goals) {
            steps += SolutionStep(
                "Height after $n bounce${if (n == 1) "" else "s"}",
                "hₙ = e²ⁿ · h₀ (each bounce keeps e² of the height)",
                "h$n = ${Fmt.num(e)}^${2 * n} × ${Fmt.num(h0)} = ${Fmt.withUnit(hn, "m")}",
            )
        }
        if (e < 1.0) {
            val dist = h0 * (1 + e * e) / (1 - e * e)
            val time = t0 * (1 + e) / (1 - e)
            ans(Goal.TOTAL_DISTANCE, SolvedValue("totalDistance", "Total distance travelled", dist, "m"))
            ans(Goal.TOTAL_TIME, SolvedValue("totalTime", "Total time until it stops", time, "s"))
            if (Goal.TOTAL_DISTANCE in goals) {
                steps += SolutionStep("Total distance", "D = h₀ (1 + e²) / (1 − e²) (geometric series)", "D = ${Fmt.num(h0)} × (1 + ${Fmt.num(e * e)}) / (1 − ${Fmt.num(e * e)}) = ${Fmt.withUnit(dist, "m")}")
            }
            if (Goal.TOTAL_TIME in goals) {
                steps += SolutionStep("Total time", "T = √(2h₀/g) · (1 + e) / (1 − e)", "T = ${Fmt.num(t0)} × (1 + ${Fmt.num(e)}) / (1 − ${Fmt.num(e)}) = ${Fmt.withUnit(time, "s")}")
            }
        } else if (Goal.TOTAL_DISTANCE in goals || Goal.TOTAL_TIME in goals) {
            assumptions += "With e = 1 the ball never stops, so the total distance and time are unlimited."
        }
        val hT = v[Quantity.TARGET_HEIGHT]?.value
        if (hT != null && e < 1.0 && hT < h0) {
            val count = ceil(ln(hT / h0) / (2 * ln(e)) + 1e-9).coerceAtLeast(1.0)
            ans(Goal.BOUNCES_TO_HEIGHT, SolvedValue("bouncesToHeight", "Bounces until below ${Fmt.withUnit(hT, "m")}", count, ""))
            if (Goal.BOUNCES_TO_HEIGHT in goals) {
                steps += SolutionStep("Bounces needed", "smallest n with e²ⁿ · h₀ < h", "n > ln(${Fmt.num(hT)} / ${Fmt.num(h0)}) / (2 ln ${Fmt.num(e)}) → n = ${Fmt.num(count)}")
            }
        }

        val kin = BounceKinematics(h0, e, g)
        val shownImpacts = kin.impactTimes.take(6)
        val window = shownImpacts.last() + if (shownImpacts.size > 1) (shownImpacts.last() - shownImpacts[shownImpacts.size - 2]) * 0.6 else t0
        val ideal = BounceKinematics(h0, 1.0, g)
        val apex = List(minOf(6, maxOf(n, 3)) + 1) { kin.apexHeight(it) }
        val trap = when {
            goals.any { it == Goal.RESTITUTION || it == Goal.ENERGY_LOSS || it == Goal.IMPACT_SPEED } &&
                goals.none { it == Goal.HEIGHT_AFTER_BOUNCES || it == Goal.BOUNCES_TO_HEIGHT } -> MisconceptionCode.ENERGY_CONSERVATION_ASSUMED
            else -> MisconceptionCode.LINEAR_BOUNCE_DECAY
        }
        val payload = bouncePayload(trap, e, h0, apex, v0, q.confidence, answers)
        val check = checkBounce(h0, e, g)
        return TextbookSolution(
            experiment = ExperimentType.BALL_BOUNCE, mode = mode, goals = goals, givens = givens, answers = answers,
            extras = extras.distinctBy { it.key }.filter { x -> answers.none { it.key == x.key } },
            steps = steps, assumptions = assumptions.distinct(),
            curve = kin.curve(window), idealCurve = ideal.curve(window),
            impactXs = shownImpacts.map { (it / window).toFloat() }, windowSec = window,
            bounce = kin, pendulum = null, apexHeights = apex, trap = trap, payload = payload, check = check,
        )
    }

    private fun bouncePayload(
        trap: MisconceptionCode, e: Double, h0: Double, apex: List<Double>, v0: Double, confidence: Double, answers: List<SolvedValue>,
    ): SocraticPromptPayload {
        val eV = SolvedValue("restitutionE", "e", e, "")
        val kept = SolvedValue("heightRetainedPct", "kept", e * e * 100, "%")
        val lost = SolvedValue("energyLossPct", "lost", 100 - e * e * 100, "%")
        val hs = apex.take(3).mapIndexed { i, h -> SolvedValue("apexHeight$i", "h$i", h, "m") }
        val speed = SolvedValue("impactSpeed", "v", v0, "m/s")
        val (observation, questions) = when (trap) {
            MisconceptionCode.ENERGY_CONSERVATION_ASSUMED -> Pair(
                "Intuition says a good bounce gives back all of its energy. Nature says otherwise: with e = ${eV.display}, " +
                    "the ball keeps ${kept.display} of its height and ${lost.display} of the energy leaves at every impact. " +
                    "It hits the floor at ${speed.display}.",
                listOf(
                    "Where could the missing energy go when the ball squashes against the floor?",
                    "Would a softer floor give a bigger or a smaller e?",
                ),
            )
            else -> Pair(
                "Intuition says a ball loses the same amount of height on every bounce. Nature keeps the same fraction instead: " +
                    "with e = ${eV.display}, each bounce keeps ${kept.display} of the height before it, so ${hs[0].display} becomes " +
                    "${hs[1].display}, then ${hs[2].display}.",
                listOf(
                    "If every bounce keeps ${kept.display} of the last height, do the gaps between bounces grow or shrink?",
                    "What would the bounces look like if no energy were lost at all?",
                ),
            )
        }
        val facts = (listOf(eV, kept, lost, speed) + hs + answers).distinctBy { it.key }.map { it.fact() }
        return SocraticPromptPayload(
            experimentType = ExperimentType.BALL_BOUNCE,
            misconceptionCode = trap,
            confidenceScore = confidence,
            headline = SocraticPayloadBuilder.HEADLINE,
            observation = observation,
            socraticQuestions = questions,
            nextStep = "Open the Ball bounce lab, drop a real ping-pong ball, and see how close nature comes to these numbers.",
            facts = facts,
            toneRules = SocraticPayloadBuilder.TONE_RULES,
        )
    }

    private fun checkBounce(h0: Double, e: Double, g: Double): SolverCheck {
        if (e >= 0.999) return SolverCheck(true, listOf("Perfectly elastic (e = 1): nothing to cross-check for losses."))
        // e and g do not depend on the drop height, so a short or very dead drop is replayed from a
        // height that gives the microphone at least three impacts to time (capped at 50 m).
        val minFall = MIN_AUDIO_GAP_SEC / (2 * e * e)
        val hCheck = maxOf(h0, (0.5 * g * minFall * minFall) * 1.05).coerceAtMost(maxOf(h0, 50.0))
        val kin = BounceKinematics(hCheck, e, g, maxImpacts = 7)
        // The lab's microphone cannot separate impacts closer than its 90 ms echo window, so only
        // the bounces a real recording could time are passed on; the camera track covers the rest.
        val all = kin.impactTimes
        val impacts = all.take(1 + all.zipWithNext().takeWhile { (a, b) -> b - a >= MIN_AUDIO_GAP_SEC }.size)
        val audio = if (impacts.size >= 3) impacts else emptyList()
        val until = (if (audio.isEmpty()) all.last() else impacts.last()) + 0.02
        val ppm = 600.0 / hCheck
        val floorY = 700.0
        val track = kin.syntheticTrack(240.0, ppm, floorY, until)
        val r = bounceSolver.solve(BounceInput(impactTimesSec = audio, trajectory = track, pxPerMeter = ppm, floorYPx = floorY, fps = 240.0))
        val lines = mutableListOf<String>()
        if (hCheck > h0 * 1.001) lines += "Replayed from ${Fmt.withUnit(hCheck, "m")} so the lab microphone can time three bounces (e and g do not depend on the height)."
        var ok = true
        val eM = r.restitutionE
        if (eM == null) {
            ok = false
            lines += "The lab solver could not measure e from this motion."
        } else {
            val good = rel(eM, e) <= CHECK_TOLERANCE
            ok = ok && good
            lines += "Lab bounce solver measured e = ${Fmt.num(eM)} from the simulated ${if (audio.isEmpty()) "camera track" else "bounce timing"} (${if (good) "agrees" else "does not agree"})."
        }
        val gM = r.gMeasured
        if (gM != null) {
            val good = rel(gM, g) <= CHECK_TOLERANCE
            ok = ok && good
            lines += "It measured g = ${Fmt.num(gM)} m/s² from the simulated camera track (${if (good) "agrees" else "does not agree"})."
        }
        return SolverCheck(ok, lines)
    }

    // ------------------------------------------------------------------ pendulum

    private fun solvePendulum(
        q: ParsedQuestion, v: Map<Quantity, Derived>, goals: List<Goal>, mode: SolutionMode, assumptions: MutableList<String>,
    ): TextbookSolution? {
        val givens = givensOf(q)
        val answers = mutableListOf<SolvedValue>()
        val extras = mutableListOf<SolvedValue>()
        val steps = mutableListOf<SolutionStep>()
        fun ans(goal: Goal, s: SolvedValue) { if (goal in goals) answers += s else extras += s }

        val thetaDeg = v[Quantity.ANGLE_DEG]?.value
        val factor = thetaDeg?.let { PendulumPhysicsSolver.largeAngleFactor(Math.toRadians(it)) } ?: 1.0
        val large = thetaDeg != null && thetaDeg > PendulumPhysicsSolver.LARGE_ANGLE_DEG

        val g: Double
        val lengthM: Double
        if (Goal.GRAVITY in goals) {
            val L = q.value(Quantity.LENGTH)!!
            val T = q.value(Quantity.PERIOD)!!
            val t0 = T / factor
            g = 4 * PI * PI * L / (t0 * t0)
            lengthM = L
            answers += SolvedValue("gravity", "Acceleration due to gravity g", g, "m/s²")
            steps += SolutionStep(
                "g from length and period",
                if (large) "g = 4π²L / T₀², with T₀ = T / (1 + θ₀²/16 + …)" else "g = 4π²L / T²",
                "g = 4π² × ${Fmt.num(L)} / ${Fmt.num(t0)}² = ${Fmt.withUnit(g, "m/s²")}",
            )
        } else {
            g = v.getValue(Quantity.GRAVITY).value
            lengthM = v[Quantity.LENGTH]?.value ?: return null
        }

        val t0 = 2 * PI * sqrt(lengthM / g)
        val tTrue = t0 * factor
        if (Goal.LENGTH in goals) {
            answers += SolvedValue("length", "Length of the pendulum L", lengthM, "m")
            val tGiven = q.value(Quantity.PERIOD)!!
            steps += SolutionStep("Length from the period", "L = gT² / 4π²", "L = ${Fmt.num(g)} × ${Fmt.num(tGiven)}² / 4π² = ${Fmt.withUnit(lengthM, "m")}")
        }
        val periodValue = SolvedValue("periodIdealSec", "Small-angle period T = 2π√(L/g)", t0, "s")
        if (Goal.PERIOD in goals || Goal.MASS_EFFECT in goals) answers += periodValue else extras += periodValue
        if (Goal.PERIOD in goals || Goal.MASS_EFFECT in goals) {
            steps += SolutionStep("Period", "T = 2π√(L/g)", "T = 2π × √(${Fmt.num(lengthM)} / ${Fmt.num(g)}) = ${Fmt.withUnit(t0, "s")}")
        }
        if (large) {
            val s = SolvedValue("periodLargeAngleSec", "Period at ${Fmt.withUnit(thetaDeg!!, "°")}", tTrue, "s")
            if (Goal.PERIOD in goals) answers += s else extras += s
            if (Goal.PERIOD in goals) {
                steps += SolutionStep(
                    "Wide-swing correction",
                    "T ≈ T₀ (1 + θ₀²/16 + 11θ₀⁴/3072 + …), θ₀ in radians",
                    "T ≈ ${Fmt.num(t0)} × ${String.format(java.util.Locale.US, "%.4f", factor)} = ${Fmt.withUnit(tTrue, "s")}",
                )
            }
        }
        ans(Goal.FREQUENCY, SolvedValue("frequency", "Frequency f = 1/T", 1 / tTrue, "Hz"))
        if (Goal.FREQUENCY in goals) {
            steps += SolutionStep("Frequency", "f = 1 / T", "f = 1 / ${Fmt.num(tTrue)} = ${Fmt.withUnit(1 / tTrue, "Hz")}")
        }
        if (Goal.MASS_EFFECT in goals) {
            steps += SolutionStep(
                "Does mass matter?",
                "Mass does not appear in T = 2π√(L/g)",
                "Gravity pulls a heavier bob harder, but it is equally harder to speed up, so the period stays ${Fmt.withUnit(t0, "s")}.",
            )
        }
        if (thetaDeg != null) {
            val th = Math.toRadians(thetaDeg)
            val rise = lengthM * (1 - cos(th))
            val vmax = sqrt(2 * g * rise)
            ans(Goal.MAX_HEIGHT, SolvedValue("riseHeight", "Height the bob rises above the lowest point", rise, "m"))
            ans(Goal.MAX_SPEED, SolvedValue("maxSpeed", "Speed at the lowest point", vmax, "m/s"))
            if (Goal.MAX_HEIGHT in goals || Goal.MAX_SPEED in goals || Goal.ENERGY in goals) {
                steps += SolutionStep("Height above the lowest point", "h = L (1 − cos θ₀)", "h = ${Fmt.num(lengthM)} × (1 − cos ${Fmt.num(thetaDeg)}°) = ${Fmt.withUnit(rise, "m")}")
            }
            if (Goal.MAX_SPEED in goals) {
                steps += SolutionStep("Speed at the bottom", "½mv² = mgh → v = √(2gh)", "v = √(2 × ${Fmt.num(g)} × ${Fmt.num(rise)}) = ${Fmt.withUnit(vmax, "m/s")}")
            }
            val m = v[Quantity.MASS]?.value
            if (m != null) {
                val energy = m * g * rise
                ans(Goal.ENERGY, SolvedValue("swingEnergy", "Energy of the swing (mgh)", energy, "J"))
                if (Goal.ENERGY in goals) {
                    steps += SolutionStep("Energy", "E = mgh", "E = ${Fmt.num(m)} × ${Fmt.num(g)} × ${Fmt.num(rise)} = ${Fmt.withUnit(energy, "J")}")
                }
            }
        }
        val gamma = v[Quantity.DAMPING_GAMMA]?.value
        if (gamma != null) {
            ans(Goal.DAMPING_RATE, SolvedValue("dampingGamma", "Damping rate γ", gamma, "1/s"))
            if (Goal.DAMPING_RATE in goals) {
                val th0 = q.value(Quantity.ANGLE_DEG)
                val th1 = q.value(Quantity.FINAL_ANGLE_DEG)
                val t = q.value(Quantity.ELAPSED_TIME)
                steps += if (th0 != null && th1 != null && t != null) {
                    SolutionStep("Damping rate", "θ = θ₀ e^(−γt) → γ = ln(θ₀/θ) / t", "γ = ln(${Fmt.num(th0)} / ${Fmt.num(th1)}) / ${Fmt.num(t)} = ${Fmt.withUnit(gamma, "1/s")}")
                } else {
                    SolutionStep("Damping rate", "θ = θ₀ e^(−γt)", "γ = ${Fmt.withUnit(gamma, "1/s")}")
                }
            }
            val elapsed = v[Quantity.ELAPSED_TIME]?.value
            if (thetaDeg != null && elapsed != null) {
                val later = thetaDeg * exp(-gamma * elapsed)
                ans(Goal.AMPLITUDE_AFTER_TIME, SolvedValue("amplitudeAfter", "Amplitude after ${Fmt.withUnit(elapsed, "s")}", later, "°"))
                if (Goal.AMPLITUDE_AFTER_TIME in goals) {
                    steps += SolutionStep("Amplitude later", "θ = θ₀ e^(−γt)", "θ = ${Fmt.num(thetaDeg)}° × e^(−${Fmt.num(gamma)} × ${Fmt.num(elapsed)}) = ${Fmt.withUnit(later, "°")}")
                }
            }
            if (gamma > 0) extras += SolvedValue("halfLife", "Time for the swing to halve", ln(2.0) / gamma, "s")
        }

        val simAngle = (thetaDeg ?: 10.0).coerceAtMost(170.0)
        if (thetaDeg == null) assumptions += "No release angle was given, so the simulation swings from 10°."
        val window = (tTrue * 4).coerceIn(2.0, 40.0)
        val kin = PendulumKinematics(lengthM, simAngle, g, gamma ?: 0.0, window)
        val ideal = PendulumKinematics(lengthM, 1.0, g, 0.0, window)
        val trap = when {
            large -> MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN
            gamma != null && gamma > 0 -> MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION
            else -> MisconceptionCode.MASS_FALL_FALLACY
        }
        val payload = pendulumPayload(trap, q, t0, tTrue, thetaDeg, gamma, v[Quantity.ELAPSED_TIME]?.value, answers, extras)
        val check = checkPendulum(lengthM, simAngle, g, gamma ?: 0.0, tTrue)
        return TextbookSolution(
            experiment = ExperimentType.DAMPED_PENDULUM, mode = mode, goals = goals, givens = givens, answers = answers,
            extras = extras.distinctBy { it.key }.filter { x -> answers.none { it.key == x.key } },
            steps = steps, assumptions = assumptions.distinct(),
            curve = kin.curve(window), idealCurve = ideal.curve(window), impactXs = emptyList(), windowSec = window,
            bounce = null, pendulum = kin, apexHeights = emptyList(), trap = trap, payload = payload, check = check,
        )
    }

    private fun pendulumPayload(
        trap: MisconceptionCode, q: ParsedQuestion, t0: Double, tTrue: Double, thetaDeg: Double?, gamma: Double?, elapsed: Double?,
        answers: List<SolvedValue>, extras: List<SolvedValue>,
    ): SocraticPromptPayload {
        val period = SolvedValue("periodIdealSec", "T", t0, "s")
        val facts = mutableListOf(period)
        val (observation, questions) = when (trap) {
            MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN -> {
                val angle = SolvedValue("releaseAngleDeg", "θ", thetaDeg!!, "°")
                val wide = SolvedValue("periodLargeAngleSec", "T", tTrue, "s")
                facts += listOf(angle, wide)
                Pair(
                    "Intuition says the textbook formula always gives the swing time. At ${angle.display} the swing is wide, " +
                        "so nature takes a little longer: ${wide.display} instead of ${period.display}.",
                    listOf(
                        "Why might a wider swing take longer than the small-angle formula says?",
                        "Below what release angle would you trust the simple formula?",
                    ),
                )
            }
            MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION -> {
                val g = SolvedValue("dampingGamma", "γ", gamma!!, "1/s")
                facts += g
                val later = answers.firstOrNull { it.key == "amplitudeAfter" } ?: extras.firstOrNull { it.key == "amplitudeAfter" }
                val decay = if (later != null && thetaDeg != null && elapsed != null) {
                    val a = SolvedValue("releaseAngleDeg", "θ", thetaDeg, "°")
                    val t = SolvedValue("elapsedSec", "t", elapsed, "s")
                    facts += listOf(a, t, later)
                    "the swing shrinks from ${a.display} to ${later.display} after ${t.display}"
                } else {
                    "the swing shrinks a little on every pass"
                }
                Pair(
                    "Intuition says a pendulum keeps swinging the same way forever. Nature has air drag: with a damping rate of " +
                        "${g.display}, $decay, while each swing still takes about ${period.display}.",
                    listOf(
                        "Where does the swing's energy go as the amplitude shrinks?",
                        "Does a smaller swing take noticeably less time, or about the same?",
                    ),
                )
            }
            else -> Pair(
                "Intuition says a heavier bob should swing faster. Nature says mass never appears in the period: this pendulum " +
                    "takes ${period.display} per swing whatever its mass, because gravity pulls a heavier bob harder but it is also harder to move.",
                listOf(
                    "If you made the string four times longer, how would the swing time change?",
                    "What would change on the Moon, where gravity is weaker?",
                ),
            )
        }
        return SocraticPromptPayload(
            experimentType = ExperimentType.DAMPED_PENDULUM,
            misconceptionCode = trap,
            confidenceScore = q.confidence,
            headline = SocraticPayloadBuilder.HEADLINE,
            observation = observation,
            socraticQuestions = questions,
            nextStep = "Open the Pendulum lab, swing an ID card on a lanyard, and see how close nature comes to these numbers.",
            facts = (facts + answers).distinctBy { it.key }.map { it.fact() },
            toneRules = SocraticPayloadBuilder.TONE_RULES,
        )
    }

    private fun checkPendulum(lengthM: Double, thetaDeg: Double, g: Double, gamma: Double, tTrue: Double): SolverCheck {
        val duration = (tTrue * 6).coerceIn(6.0, 40.0)
        val kin = PendulumKinematics(lengthM, thetaDeg, g, gamma, duration)
        val ppm = 600.0 / lengthM
        val pivot = Point2D(640f, 80f)
        val r = pendulumSolver.solve(PendulumInput(kin.syntheticTrack(120.0, pivot, ppm), pivot, ppm, lengthM))
        val lines = mutableListOf<String>()
        if (r.confidenceScore < 0.5 || r.gMeasured == null) {
            return SolverCheck(false, listOf("The lab pendulum solver could not follow this motion (it may die out too fast), so the answer is from the formulas only."))
        }
        var ok = true
        val gGood = rel(r.gMeasured!!, g) <= CHECK_TOLERANCE
        ok = ok && gGood
        lines += "Lab pendulum solver measured g = ${Fmt.num(r.gMeasured!!)} m/s² from a simulated swing (${if (gGood) "agrees" else "does not agree"})."
        r.periodMeasuredSec?.let { tm ->
            val good = rel(tm, tTrue) <= CHECK_TOLERANCE
            ok = ok && good
            lines += "It timed one swing at ${Fmt.withUnit(tm, "s")} (${if (good) "agrees" else "does not agree"})."
        }
        if (gamma > 0) {
            r.dampingGamma?.let { gm ->
                val good = abs(gm - gamma) <= maxOf(0.05 * gamma, 0.002)
                ok = ok && good
                lines += "It measured a damping rate of ${Fmt.withUnit(gm, "1/s")} (${if (good) "agrees" else "does not agree"})."
            }
        }
        return SolverCheck(ok, lines)
    }

    // ------------------------------------------------------------------ shared

    private fun finishTutorless(
        q: ParsedQuestion, type: ExperimentType, givens: List<SolvedValue>, answers: List<SolvedValue>, extras: List<SolvedValue>,
        steps: List<SolutionStep>, assumptions: List<String>, goals: List<Goal>, mode: SolutionMode, h0: Double,
    ): TextbookSolution {
        // Only the fall is known (no restitution): show the drop and say what else is needed.
        val g = Derivation.closure(q.knowns).getValue(Quantity.GRAVITY).value
        val kin = BounceKinematics(h0, 0.0001, g, maxImpacts = 2)
        val window = kin.impactTimes.first() * 1.4
        val v0 = answers.firstOrNull { it.key == "impactSpeed" } ?: extras.first { it.key == "impactSpeed" }
        val payload = SocraticPromptPayload(
            experimentType = type,
            misconceptionCode = MisconceptionCode.MASS_FALL_FALLACY,
            confidenceScore = q.confidence,
            headline = SocraticPayloadBuilder.HEADLINE,
            observation = "Intuition says a heavier ball falls faster. Nature says every ball dropped from ${Fmt.withUnit(h0, "m")} " +
                "reaches the floor at ${v0.display}, whatever its mass.",
            socraticQuestions = listOf("How high do you think it will bounce back, and what would that tell you about the floor?"),
            nextStep = "Add the coefficient of restitution or the rebound height to see every bounce.",
            facts = (listOf(SolvedValue("dropHeight", "h", h0, "m"), v0) + answers).distinctBy { it.key }.map { it.fact() },
            toneRules = SocraticPayloadBuilder.TONE_RULES,
        )
        return TextbookSolution(
            experiment = type, mode = mode, goals = goals, givens = givens, answers = answers,
            extras = extras.filter { x -> answers.none { it.key == x.key } }, steps = steps, assumptions = assumptions.distinct(),
            curve = kin.curve(window), idealCurve = emptyList(), impactXs = listOf((kin.impactTimes.first() / window).toFloat()),
            windowSec = window, bounce = kin, pendulum = null, apexHeights = listOf(h0), trap = payload.misconceptionCode,
            payload = payload, check = SolverCheck(true, listOf("Only the fall is known, so there are no bounces to cross-check yet.")),
        )
    }

    private fun givensOf(q: ParsedQuestion): List<SolvedValue> = q.knowns.map {
        SolvedValue("given_${it.quantity.name}", it.quantity.label, it.value, it.quantity.unit)
    }

    private fun rel(a: Double, b: Double) = if (b == 0.0) abs(a) else abs(a - b) / abs(b)

    companion object {
        /** True when [solve] has enough to work with (a drop height, or a pendulum length or period). */
        fun canSolve(q: ParsedQuestion): Boolean {
            val type = q.experiment ?: return false
            if (q.status == ParseStatus.UNSUPPORTED || q.status == ParseStatus.UNREADABLE) return false
            val v = Derivation.closure(q.knowns)
            return when (type) {
                ExperimentType.BALL_BOUNCE -> Quantity.DROP_HEIGHT in v
                ExperimentType.DAMPED_PENDULUM -> Quantity.LENGTH in v
            }
        }

        /** CLAUDE.md rule 2's ±2%: the textbook answer and the lab solver must agree this closely. */
        const val CHECK_TOLERANCE = 0.02

        /** Shortest flight the lab's acoustic detector keeps (its echo window is 90 ms). */
        const val MIN_AUDIO_GAP_SEC = 0.1
    }
}

/** A value available to the solver: given by the question, derived from other values, or assumed. */
data class Derived(val value: Double, val how: String?)

/** Fills in values that follow directly from others (e from two heights, γ from two amplitudes, …). */
object Derivation {
    fun closure(knowns: List<Known>): Map<Quantity, Derived> {
        val m = linkedMapOf<Quantity, Derived>()
        knowns.forEach { m[it.quantity] = Derived(it.value, null) }
        if (Quantity.GRAVITY !in m) m[Quantity.GRAVITY] = Derived(QuestionParser.DEFAULT_G, null)
        val h0 = m[Quantity.DROP_HEIGHT]?.value
        val h1 = m[Quantity.REBOUND_HEIGHT]?.value
        val e = m[Quantity.RESTITUTION]?.value
        if (e == null && h0 != null && h1 != null && h1 <= h0) {
            val v = sqrt(h1 / h0)
            m[Quantity.RESTITUTION] = Derived(v, "e = √(h₁/h₀) = √(${Fmt.num(h1)} / ${Fmt.num(h0)}) = ${Fmt.num(v)}")
        }
        if (h0 == null && h1 != null && e != null && e > 0) {
            m[Quantity.DROP_HEIGHT] = Derived(h1 / (e * e), "h₀ = h₁ / e² = ${Fmt.num(h1 / (e * e))} m")
        }
        val g = m.getValue(Quantity.GRAVITY).value
        val period = m[Quantity.PERIOD]?.value
        if (Quantity.LENGTH !in m && period != null) {
            val l = g * period * period / (4 * PI * PI)
            m[Quantity.LENGTH] = Derived(l, "L = gT²/4π² = ${Fmt.num(l)} m")
        }
        val a0 = m[Quantity.ANGLE_DEG]?.value
        val a1 = m[Quantity.FINAL_ANGLE_DEG]?.value
        val t = m[Quantity.ELAPSED_TIME]?.value
        if (Quantity.DAMPING_GAMMA !in m && a0 != null && a1 != null && t != null && a1 < a0 && t > 0) {
            val gamma = ln(a0 / a1) / t
            m[Quantity.DAMPING_GAMMA] = Derived(gamma, "γ = ln(θ₀/θ) / t = ${Fmt.num(gamma)} /s")
        }
        return m
    }
}
