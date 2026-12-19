package com.prayoglens.textbook

import com.prayoglens.contracts.ExperimentType

/**
 * A physical quantity that a textbook bounce or pendulum question can state. Values are always
 * stored in SI ([unit]); the parser converts cm, mm, g, minutes and so on.
 */
enum class Quantity(val unit: String, val label: String, val experiment: ExperimentType?) {
    DROP_HEIGHT("m", "Drop height h₀", ExperimentType.BALL_BOUNCE),
    REBOUND_HEIGHT("m", "First rebound height h₁", ExperimentType.BALL_BOUNCE),
    RESTITUTION("", "Coefficient of restitution e", ExperimentType.BALL_BOUNCE),
    BOUNCE_COUNT("", "Number of bounces n", ExperimentType.BALL_BOUNCE),
    TARGET_HEIGHT("m", "Height to stay below", ExperimentType.BALL_BOUNCE),
    LENGTH("m", "String length L", ExperimentType.DAMPED_PENDULUM),
    ANGLE_DEG("°", "Release angle θ₀", ExperimentType.DAMPED_PENDULUM),
    FINAL_ANGLE_DEG("°", "Later amplitude θ", ExperimentType.DAMPED_PENDULUM),
    PERIOD("s", "Period T", ExperimentType.DAMPED_PENDULUM),
    DAMPING_GAMMA("1/s", "Damping rate γ", ExperimentType.DAMPED_PENDULUM),
    ELAPSED_TIME("s", "Elapsed time t", ExperimentType.DAMPED_PENDULUM),
    MASS("kg", "Mass m", null),
    GRAVITY("m/s²", "Gravity g", null),
    ;

    /** Whether a student-entered value is physically meaningful. */
    fun isValid(v: Double): Boolean = v.isFinite() && when (this) {
        RESTITUTION -> v > 0.0 && v <= 1.0
        BOUNCE_COUNT -> v >= 1.0 && v <= 50.0 && v == Math.rint(v)
        ANGLE_DEG, FINAL_ANGLE_DEG -> v > 0.0 && v < 180.0
        GRAVITY -> v > 0.5 && v < 50.0
        DAMPING_GAMMA -> v >= 0.0 && v < 50.0
        else -> v > 0.0 && v < 1.0e5
    }
}

/** What the question asks for. Each goal belongs to one experiment and needs [requires] (after derivation). */
enum class Goal(val experiment: ExperimentType, val title: String, val requires: Set<Quantity>) {
    HEIGHT_AFTER_BOUNCES(ExperimentType.BALL_BOUNCE, "Height after n bounces", setOf(Quantity.DROP_HEIGHT, Quantity.RESTITUTION)),
    RESTITUTION(ExperimentType.BALL_BOUNCE, "Coefficient of restitution", setOf(Quantity.RESTITUTION)),
    ENERGY_LOSS(ExperimentType.BALL_BOUNCE, "Energy lost per bounce", setOf(Quantity.RESTITUTION)),
    IMPACT_SPEED(ExperimentType.BALL_BOUNCE, "Speed at impact and rebound", setOf(Quantity.DROP_HEIGHT)),
    TOTAL_DISTANCE(ExperimentType.BALL_BOUNCE, "Total distance before stopping", setOf(Quantity.DROP_HEIGHT, Quantity.RESTITUTION)),
    TOTAL_TIME(ExperimentType.BALL_BOUNCE, "Total time before stopping", setOf(Quantity.DROP_HEIGHT, Quantity.RESTITUTION)),
    BOUNCES_TO_HEIGHT(ExperimentType.BALL_BOUNCE, "Bounces until below a height", setOf(Quantity.DROP_HEIGHT, Quantity.RESTITUTION, Quantity.TARGET_HEIGHT)),
    PERIOD(ExperimentType.DAMPED_PENDULUM, "Period of the pendulum", setOf(Quantity.LENGTH)),
    FREQUENCY(ExperimentType.DAMPED_PENDULUM, "Frequency of the pendulum", setOf(Quantity.LENGTH)),
    LENGTH(ExperimentType.DAMPED_PENDULUM, "Length from the period", setOf(Quantity.PERIOD)),
    GRAVITY(ExperimentType.DAMPED_PENDULUM, "g from length and period", setOf(Quantity.LENGTH, Quantity.PERIOD)),
    MAX_SPEED(ExperimentType.DAMPED_PENDULUM, "Speed at the lowest point", setOf(Quantity.LENGTH, Quantity.ANGLE_DEG)),
    MAX_HEIGHT(ExperimentType.DAMPED_PENDULUM, "Height the bob rises", setOf(Quantity.LENGTH, Quantity.ANGLE_DEG)),
    ENERGY(ExperimentType.DAMPED_PENDULUM, "Energy of the swing", setOf(Quantity.LENGTH, Quantity.ANGLE_DEG, Quantity.MASS)),
    AMPLITUDE_AFTER_TIME(ExperimentType.DAMPED_PENDULUM, "Amplitude after time t", setOf(Quantity.ANGLE_DEG, Quantity.DAMPING_GAMMA, Quantity.ELAPSED_TIME)),
    DAMPING_RATE(ExperimentType.DAMPED_PENDULUM, "Damping rate", setOf(Quantity.DAMPING_GAMMA)),
    MASS_EFFECT(ExperimentType.DAMPED_PENDULUM, "Does mass change the period?", setOf(Quantity.LENGTH)),
}

/** One value the question states (or the student typed), with the words it came from. */
data class Known(val quantity: Quantity, val value: Double, val source: String)

/** How far the parser got. Drives the honest message the student sees. */
enum class ParseStatus {
    /** A known problem type was matched and every value it needs is present. */
    READY,
    /** The experiment is clear but a goal or a value is missing: the student can fill it in. */
    NEEDS_VALUES,
    /** The question is not about a ball bounce or a pendulum. */
    UNSUPPORTED,
    /** Too little readable text to work with. */
    UNREADABLE,
}

/**
 * Result of reading a question. [confidence] (0..1) combines the OCR confidence with how much of
 * the question the parser understood; below [LOW_CONFIDENCE] the app asks the student to check.
 */
data class ParsedQuestion(
    val text: String,
    val experiment: ExperimentType?,
    val knowns: List<Known>,
    val goals: List<Goal>,
    val status: ParseStatus,
    val confidence: Double,
    val ocrConfidence: Double,
    /** Shame-free sentences that explain anything the parser could not do. */
    val notes: List<String>,
    /** Numbers in the text that the parser could not assign to a quantity. */
    val unassignedNumbers: List<String>,
    val unsupportedTopic: String? = null,
) {
    fun value(q: Quantity): Double? = knowns.lastOrNull { it.quantity == q }?.value

    val isLowConfidence: Boolean get() = confidence < LOW_CONFIDENCE

    companion object {
        const val LOW_CONFIDENCE = 0.6
    }
}
