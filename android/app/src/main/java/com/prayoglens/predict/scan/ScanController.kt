package com.prayoglens.predict.scan

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.slm.CoachReply
import com.prayoglens.textbook.Goal
import com.prayoglens.textbook.ParseStatus
import com.prayoglens.textbook.ParsedQuestion
import com.prayoglens.textbook.Quantity
import com.prayoglens.textbook.QuestionParser
import com.prayoglens.textbook.TextbookSolution
import com.prayoglens.textbook.TextbookSolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A photo to read. The Android implementation wraps a content Uri; tests use a fake. */
interface ScanImage

/** Text read from a photo. [confidence] is the recognizer's mean line confidence, 0..1. */
data class OcrResult(val text: String, val confidence: Double)

/**
 * On-device text recognizer. It holds native vision memory, so [ScanController] creates one per
 * photo and always [close]s it before the coach (and any language model) runs: CLAUDE.md rule 3.
 */
interface QuestionReader : AutoCloseable {
    suspend fun read(image: ScanImage): OcrResult
    override fun close()
}

enum class ScanStage { CLOSED, START, READING, UNDERSTANDING, REVIEW, SOLVING, SOLVED }

data class ScanUiState(
    val stage: ScanStage = ScanStage.CLOSED,
    /** What the student sees and may edit: the OCR text or what they typed. */
    val text: String = "",
    val fromPhoto: Boolean = false,
    val parsed: ParsedQuestion? = null,
    val experiment: ExperimentType? = null,
    val goals: List<Goal> = emptyList(),
    /** Raw text of each value field, so a half-typed "0." is not lost. */
    val fields: Map<Quantity, String> = emptyMap(),
    val solution: TextbookSolution? = null,
    val coach: CoachReply? = null,
    /** Set when the NCERT pipeline solved the question; the screen then shows the animated explanation. */
    val ncert: NcertScanResult.Solved? = null,
    /** Honest, shame-free message about what happened (unreadable photo, unsupported topic…). */
    val message: String? = null,
) {
    val canSolve: Boolean get() = parsed?.experiment != null && parsed.status != ParseStatus.UNSUPPORTED &&
        TextbookSolver.canSolve(parsed)
}

/**
 * Scan-a-question flow: photo (or typed text) → on-device OCR → deterministic parser → review →
 * textbook solver + lab-solver cross-check → grounded coach.
 *
 * The hybrid rule from the mentor review: a question that matches a known problem type with every
 * value present and a confident read is solved straight away; anything else stops at REVIEW so the
 * student can confirm or edit the values, and a question with no known type goes to the tutor path.
 *
 * @param readerFactory makes a fresh recognizer for each photo (closed right after reading).
 * @param coach explains a solution; the app passes the session's GuardedCoach (template by default,
 *        on-device model only when installed and the phone allows it, always guardrail-checked).
 */
class ScanController(
    private val scope: CoroutineScope,
    private val readerFactory: () -> QuestionReader,
    private val coach: suspend (SocraticPromptPayload) -> CoachReply,
    private val computeDispatcher: CoroutineDispatcher,
    private val solver: TextbookSolver = TextbookSolver(),
    private val log: (String) -> Unit = {},
    private val ncert: NcertPipeline? = null,
) {
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    /** True while a recognizer exists. The coach refuses to run while it is true. */
    @Volatile var readerOpen: Boolean = false
        private set

    private var job: Job? = null

    fun open() {
        job?.cancel()
        _state.value = ScanUiState(stage = ScanStage.START)
    }

    fun close() {
        job?.cancel()
        _state.value = ScanUiState()
    }

    /** Back: from a result to the values, from the values to the start, from the start out. */
    fun back() {
        when (_state.value.stage) {
            ScanStage.SOLVED, ScanStage.SOLVING -> {
                job?.cancel()
                _state.update {
                    // An NCERT answer has no lab values to edit: go back to the question text so it can be corrected and read again.
                    val parsed = if (it.ncert != null) QuestionParser.parse(it.text) else it.parsed
                    it.copy(stage = ScanStage.REVIEW, solution = null, coach = null, ncert = null, parsed = parsed, experiment = parsed?.experiment ?: it.experiment)
                }
            }
            ScanStage.REVIEW, ScanStage.READING, ScanStage.UNDERSTANDING -> { job?.cancel(); _state.value = ScanUiState(stage = ScanStage.START) }
            ScanStage.START -> close()
            ScanStage.CLOSED -> Unit
        }
    }

    fun readPhoto(image: ScanImage) {
        job?.cancel()
        _state.value = ScanUiState(stage = ScanStage.READING, fromPhoto = true)
        job = scope.launch {
            val result = try {
                val reader = readerFactory()
                readerOpen = true
                try {
                    reader.read(image)
                } finally {
                    reader.close()
                    readerOpen = false
                    log("OCR recognizer closed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("OCR failed: ${e::class.simpleName}: ${e.message}")
                _state.value = ScanUiState(
                    stage = ScanStage.REVIEW,
                    fromPhoto = true,
                    message = "The photo could not be read on this phone. You can type the question instead.",
                )
                return@launch
            }
            applyText(result.text, result.confidence, fromPhoto = true, autoSolve = true, image = image)
        }
    }

    /** Typed question (or the OCR text after the student corrected it). */
    fun submitText(text: String) {
        job?.cancel()
        applyText(text, confidence = 1.0, fromPhoto = false, autoSolve = true)
    }

    /** Edits the text box without re-reading (the student re-reads with [submitText]). */
    fun editText(text: String) = _state.update { it.copy(text = text) }

    fun setExperiment(type: ExperimentType) {
        val s = _state.value
        if (s.experiment == type) return
        reevaluate(s.copy(experiment = type, goals = s.goals.filter { it.experiment == type }))
    }

    fun toggleGoal(goal: Goal) {
        val s = _state.value
        val goals = if (goal in s.goals) s.goals - goal else s.goals + goal
        reevaluate(s.copy(goals = goals))
    }

    fun setField(q: Quantity, raw: String) {
        val s = _state.value
        reevaluate(s.copy(fields = s.fields + (q to raw)))
    }

    fun solve() {
        val s = _state.value
        val parsed = s.parsed ?: return
        if (!s.canSolve) return
        job?.cancel()
        _state.update { it.copy(stage = ScanStage.SOLVING, message = null) }
        job = scope.launch {
            val solution = withContext(computeDispatcher) { solver.solve(parsed) }
            if (solution == null) {
                _state.update { it.copy(stage = ScanStage.REVIEW, message = "These values are not enough to work anything out yet.") }
                return@launch
            }
            _state.update { it.copy(stage = ScanStage.SOLVED, solution = solution, coach = null) }
            check(!readerOpen) { "The text recognizer must be closed before the coach runs" }
            val reply = coach(solution.payload)
            _state.update { if (it.solution === solution) it.copy(coach = reply) else it }
        }
    }

    private fun applyText(text: String, confidence: Double, fromPhoto: Boolean, autoSolve: Boolean, image: ScanImage? = null) {
        val parsed = QuestionParser.parse(text, confidence)
        log("parsed: status=${parsed.status} experiment=${parsed.experiment} goals=${parsed.goals} confidence=${"%.2f".format(java.util.Locale.US, parsed.confidence)}")
        val message = when (parsed.status) {
            ParseStatus.UNREADABLE, ParseStatus.UNSUPPORTED -> parsed.notes.firstOrNull()
            else -> null
        }
        val next = ScanUiState(
            stage = ScanStage.REVIEW,
            text = parsed.text.ifBlank { text },
            fromPhoto = fromPhoto,
            parsed = parsed,
            experiment = parsed.experiment,
            goals = parsed.goals,
            fields = parsed.knowns.associate { it.quantity to fieldText(it.value) },
            message = message,
        )
        // A confidently read lab question keeps the lab flow. Anything else (kinematics, projectiles, optics, …, or a
        // question the lab parser only half understood) is offered to the NCERT pipeline first, and falls back to REVIEW.
        if (ncert != null && !(parsed.experiment != null && parsed.status == ParseStatus.READY)) {
            runNcert(text, confidence, fromPhoto, image, fallback = next)
            return
        }
        _state.value = next
        // Hybrid flow: a confidently read question of a known type is answered at once.
        if (autoSolve && parsed.status == ParseStatus.READY && !parsed.isLowConfidence) solve()
    }

    private fun runNcert(text: String, confidence: Double, fromPhoto: Boolean, image: ScanImage?, fallback: ScanUiState) {
        val pipeline = ncert ?: return
        _state.value = ScanUiState(stage = ScanStage.UNDERSTANDING, text = text, fromPhoto = fromPhoto)
        job?.cancel()
        job = scope.launch {
            val result = try {
                pipeline.run(text, confidence, image)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("NCERT pipeline failed: ${e::class.simpleName}: ${e.message}")
                NcertScanResult.NotNcert("pipeline error")
            }
            _state.value = when (result) {
                is NcertScanResult.Solved -> ScanUiState(stage = ScanStage.SOLVED, text = text, fromPhoto = fromPhoto, ncert = result)
                is NcertScanResult.Abstain -> fallback.copy(message = result.message)
                is NcertScanResult.Unsolvable -> fallback.copy(message = result.message)
                is NcertScanResult.NotNcert -> fallback
            }
        }
    }

    private fun reevaluate(s: ScanUiState) {
        val base = s.parsed ?: QuestionParser.parse(s.text)
        val type = s.experiment ?: base.experiment
        if (type == null) {
            _state.value = s
            return
        }
        val values = s.fields.mapNotNull { (q, raw) -> raw.trim().replace(',', '.').toDoubleOrNull()?.let { q to it } }.toMap()
        val parsed = QuestionParser.edit(base, type, values, s.goals)
        _state.value = s.copy(parsed = parsed, experiment = type, stage = ScanStage.REVIEW, solution = null, coach = null, message = null)
    }

    companion object {
        fun fieldText(v: Double): String {
            val s = String.format(java.util.Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')
            return if (s == "-0") "0" else s
        }
    }
}
