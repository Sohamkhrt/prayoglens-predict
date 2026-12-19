package com.prayoglens.predict.scan

import com.prayoglens.ncert.AnimationSceneSpec
import com.prayoglens.ncert.BridgeResult
import com.prayoglens.ncert.NcertSolverBridge
import com.prayoglens.ncert.QuestionSolveRequest
import com.prayoglens.ncert.VerifiedSolution
import com.prayoglens.predict.handoff.ScanPhaseGate
import com.prayoglens.predict.metrics.ScanMetricsRecorder
import com.prayoglens.slm.NcertExplainer
import com.prayoglens.slm.NcertExplanation
import com.prayoglens.slm.NcertSceneAudit
import com.prayoglens.slm.QuestionReaderChain
import com.prayoglens.slm.ReaderChoice
import com.prayoglens.slm.ReaderTier
import com.prayoglens.slm.VisionQuestionEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

sealed interface NcertScanResult {
    data class Solved(
        val solution: VerifiedSolution,
        val scene: AnimationSceneSpec,
        val explanation: NcertExplanation,
        val reader: ReaderTier,
        /** Why this tier was picked for this phone (shown in the badge and the HUD). */
        val readerReason: String,
        val readMs: Long,
    ) : NcertScanResult

    /** Reader confidence under 0.5: "retake the photo / crop the equation", no guess. */
    data class Abstain(val confidence: Double, val message: String) : NcertScanResult

    data class Unsolvable(val message: String) : NcertScanResult

    /** Nothing in the NCERT topic list matched; the older lab-question flow takes over. */
    data class NotNcert(val detail: String) : NcertScanResult
}

/**
 * Photo or text → reader (VLM, or OCR + compact model, or OCR + rules) → deterministic solver →
 * guardrail-checked explanation → animation scene.
 *
 * Memory order (CLAUDE.md rule 3), enforced here:
 * 1. the OCR recognizer is already closed ([readerOpen] is checked);
 * 2. [ScanPhaseGate.beforeReaderModelLoad] releases CameraX and the live tracker, then the reader model loads;
 * 3. the chain closes each reader as soon as it is done, then [ScanPhaseGate.afterReaderModelClosed];
 * 4. the explanation model (if any) runs and is released, and only then does
 *    [ScanPhaseGate.animationStarts] let the animation player run.
 * So the vision stack, the reader weights, the explanation weights and the animation never overlap.
 */
class NcertPipeline(
    private val choose: () -> ReaderChoice,
    private val makeReaders: (ReaderChoice) -> List<() -> VisionQuestionEngine>,
    private val encodeImage: suspend (ScanImage) -> ByteArray?,
    private val bridge: NcertSolverBridge,
    private val explainer: NcertExplainer,
    private val releaseExplainerModel: () -> Unit,
    private val gate: ScanPhaseGate,
    private val metrics: ScanMetricsRecorder,
    private val readerOpen: () -> Boolean,
    private val deviceRamMb: () -> Int,
    private val rssMb: () -> Double?,
    private val dispatcher: CoroutineDispatcher,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    suspend fun run(ocrText: String, ocrConfidence: Double, image: ScanImage?): NcertScanResult {
        check(!readerOpen()) { "The text recognizer must be closed before a reader model loads" }
        val choice = choose()
        log("reader tier=${choice.tier} (${choice.reason})")
        val t0 = clockMs()

        val imageBytes = if (choice.tier == ReaderTier.VLM && image != null) withContext(dispatcher) { encodeImage(image) } else null
        if (choice.tier != ReaderTier.OCR_RULES) gate.beforeReaderModelLoad()
        val request = QuestionSolveRequest(imageRef = image?.toString(), ocrText = ocrText, ocrConfidence = ocrConfidence, deviceRamMb = deviceRamMb())
        val outcome = try {
            withContext(dispatcher) { QuestionReaderChain(makeReaders(choice)).read(request, imageBytes) }
        } finally {
            if (choice.tier != ReaderTier.OCR_RULES) gate.afterReaderModelClosed()
        }
        val readMs = clockMs() - t0
        val read = outcome.result
        val spec = read.spec ?: return NcertScanResult.NotNcert(read.failure ?: "no reader could read the question")
        metrics.onRead(read.tier, readMs)

        val solved = when (val r = withContext(dispatcher) { bridge.solve(spec) }) {
            is BridgeResult.Abstain -> return NcertScanResult.Abstain(r.confidence, r.message)
            is BridgeResult.Unsolvable -> return NcertScanResult.Unsolvable(r.message)
            is BridgeResult.Solved -> r
        }

        val findings = NcertSceneAudit.audit(solved.scene, solved.solution)
        if (findings.isNotEmpty()) {
            metrics.onGuardrailRejection(findings.size)
            log("scene audit rejected: ${findings.joinToString { "${it.where}: ${it.offending}" }}")
            return NcertScanResult.Unsolvable("I could not verify every number in the explanation, so I am not showing it. Please retake the photo or edit the question text.")
        }
        val explanation = try {
            explainer.explain(solved.solution)
        } finally {
            releaseExplainerModel()
        }
        gate.animationStarts()
        metrics.onAnimationStart(rssMb())
        return NcertScanResult.Solved(solved.solution, solved.scene, explanation, read.tier, choice.reason, readMs)
    }
}
