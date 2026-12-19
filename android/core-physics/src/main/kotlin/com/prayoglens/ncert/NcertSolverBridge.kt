package com.prayoglens.ncert

import kotlin.math.abs
import kotlin.math.max

/** Where the bridge reports what it did. The app turns these into HackMetrics counters and logcat lines. */
interface BridgeTelemetry {
    fun onAbstain(confidence: Double, source: String)
    fun onVlmDisagreement(topic: NcertTopic, disagreements: List<Disagreement>)
    fun onSolved(topic: NcertTopic, checkPassed: Boolean)
}

class InMemoryBridgeTelemetry : BridgeTelemetry {
    val abstains = mutableListOf<Pair<Double, String>>()
    val disagreements = mutableListOf<Pair<NcertTopic, List<Disagreement>>>()
    val solved = mutableListOf<Pair<NcertTopic, Boolean>>()
    override fun onAbstain(confidence: Double, source: String) { abstains += confidence to source }
    override fun onVlmDisagreement(topic: NcertTopic, disagreements: List<Disagreement>) { this.disagreements += topic to disagreements }
    override fun onSolved(topic: NcertTopic, checkPassed: Boolean) { solved += topic to checkPassed }
}

sealed interface BridgeResult {
    data class Solved(val solution: VerifiedSolution, val scene: AnimationSceneSpec) : BridgeResult
    /** Reader confidence was below [NcertSolverBridge.ABSTAIN_BELOW]: ask for a retake instead of guessing. */
    data class Abstain(val confidence: Double, val message: String) : BridgeResult
    data class Unsolvable(val message: String) : BridgeResult
}

/**
 * Routes whatever the reader extracted through the deterministic [NcertSolver] first.
 *
 * - Confidence below [ABSTAIN_BELOW] → [BridgeResult.Abstain] with a "retake photo / crop equation" prompt.
 * - Numbers the VLM claimed are compared with the solver's; any that differ by more than [tolerance]
 *   are recorded as [Disagreement]s and the solver's value is what the student sees (recompute).
 * - If the solver's own independent check fails, no number is shown.
 */
class NcertSolverBridge(
    private val solver: NcertSolver = NcertSolver(),
    private val tolerance: Double = 0.02,
    private val telemetry: BridgeTelemetry = InMemoryBridgeTelemetry(),
) {
    fun solve(spec: ExtractedProblemSpec): BridgeResult {
        if (spec.confidence < ABSTAIN_BELOW) {
            telemetry.onAbstain(spec.confidence, spec.source)
            return BridgeResult.Abstain(spec.confidence, RETAKE_PROMPT)
        }
        return when (val out = solver.solve(spec)) {
            is NcertSolveOutcome.Unsolvable -> BridgeResult.Unsolvable(out.message)
            is NcertSolveOutcome.Solved -> {
                val sol = out.solution
                telemetry.onSolved(sol.topic, sol.solverCheckPassed)
                if (!sol.solverCheckPassed) {
                    return BridgeResult.Unsolvable("My own double-check did not agree with the first answer, so I will not show a number. Please check the values or crop the equation and retake the photo.")
                }
                val diffs = spec.claimedAnswers.mapNotNull { (key, claimed) ->
                    val truth = sol.answer(key) ?: return@mapNotNull null
                    if (abs(claimed - truth) > tolerance * max(abs(truth), 1e-9)) Disagreement(key, claimed, truth) else null
                }
                if (diffs.isNotEmpty()) telemetry.onVlmDisagreement(sol.topic, diffs)
                BridgeResult.Solved(sol.copy(disagreements = diffs), out.scene)
            }
        }
    }

    companion object {
        const val ABSTAIN_BELOW = 0.5
        const val RETAKE_PROMPT = "I am not sure I read this question correctly. Could you retake the photo a little closer in even light, or crop to just the numbers and the question line? I would rather ask than guess."
    }
}
