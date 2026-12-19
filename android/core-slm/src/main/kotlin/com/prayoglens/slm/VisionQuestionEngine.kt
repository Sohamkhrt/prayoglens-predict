package com.prayoglens.slm

import com.prayoglens.ncert.ExtractedProblemSpec
import com.prayoglens.ncert.NcertTextExtractor
import com.prayoglens.ncert.QuestionSolveRequest
import com.prayoglens.ncert.VlmJsonParser
import com.prayoglens.ncert.VlmParseResult
import kotlinx.coroutines.CancellationException

/** How a question was read, best to cheapest. Shown to the student and logged. */
enum class ReaderTier(val badge: String) {
    VLM("On-device vision-language model"),
    OCR_COMPACT_LLM("OCR + compact on-device model"),
    OCR_RULES("OCR + rule-based reader"),
}

data class ExtractionResult(
    /** Null when this reader could not produce a usable spec; the chain then tries the next tier. */
    val spec: ExtractedProblemSpec?,
    val tier: ReaderTier,
    /** Raw model text (empty for the rule reader); kept for debugging and the HUD. */
    val rawText: String = "",
    val warnings: List<String> = emptyList(),
    val failure: String? = null,
    val latencyMs: Long = 0,
)

/**
 * Reads a photographed (or OCR'd) NCERT question into an [ExtractedProblemSpec]. It reads; it never
 * solves. Same memory contract as [SlmEngine] (CLAUDE.md rule 3): [load] only after CameraX and the
 * OCR recognizer are closed, [close] before the animation player starts.
 */
interface VisionQuestionEngine : AutoCloseable {
    val tier: ReaderTier
    val isLoaded: Boolean
    suspend fun load(): SlmLoadReport

    /** [imageBytes] is a downscaled JPEG/PNG of the photo, used by the VLM tier only. */
    suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?): ExtractionResult
    override fun close()
}

/** What the readers are told. The model only extracts; every number it writes beyond the givens is "claimedAnswers". */
object NcertPrompts {
    const val SYSTEM = """You read NCERT Class 9-12 physics questions for a school student.
Do NOT solve the question. Do NOT calculate. Extract what the question states and reply with ONE JSON object and nothing else:
{"topic": one of KINEMATICS_1D, FREE_FALL, PROJECTILE, SHM_PENDULUM, WORK_ENERGY, CIRCULAR_MOTION, OPTICS_MIRROR, OPTICS_LENS, VECTORS,
 "givens": [{"name": symbol, "value": number in SI units, "unit": text}],
 "unknowns": [symbols the question asks for],
 "diagramType": one of MOTION_LINE, PROJECTILE_ARC, FREE_FALL, PENDULUM, CIRCLE, RAY_DIAGRAM, VECTOR_TRIANGLE, ENERGY_SLIDE,
 "confidence": number from 0 to 1 for how sure you are that you read the question correctly,
 "claimedAnswers": {} (leave empty unless you are asked for it)}
Symbols: KINEMATICS_1D u v a t s | FREE_FALL u v t h g | PROJECTILE u theta h0 g (outputs T R H) | SHM_PENDULUM L T g theta0 (outputs T f omega L g vmax)
| WORK_ENERGY m v h F d theta t KE W g (outputs KE PE W P v h) | CIRCULAR_MOTION r v T f omega rpm m (outputs v omega T f ac Fc)
| OPTICS_MIRROR / OPTICS_LENS u v f R ho in cm with Cartesian signs (outputs v u f m hi) | VECTORS A B angle (outputs R alpha).
Convert units to SI (km/h to m/s, cm to m, minutes to s) except optics distances, which stay in cm. Angles are in degrees.
If the picture is blurry or the numbers are unreadable, set confidence below 0.5."""

    fun user(ocrText: String?): String =
        if (ocrText.isNullOrBlank()) "Read the question in the photo and return the JSON." else "Question text (from OCR, may contain mistakes):\n$ocrText\n\nReturn the JSON."
}

/** The always-available reader: deterministic rules over the OCR text. No model, no memory. */
class RulesQuestionEngine(private val clockMs: () -> Long = System::currentTimeMillis) : VisionQuestionEngine {
    override val tier = ReaderTier.OCR_RULES
    override val isLoaded = true
    override suspend fun load() = SlmLoadReport(0)
    override fun close() = Unit

    override suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?): ExtractionResult {
        val t0 = clockMs()
        val text = request.ocrText.orEmpty()
        val spec = NcertTextExtractor.extract(text, request.ocrConfidence)
        return ExtractionResult(
            spec, tier, failure = if (spec == null) "the rule reader found no NCERT topic or numbers" else null, latencyMs = clockMs() - t0,
        )
    }
}

/**
 * Tier 2: OCR text goes to the compact (0.5-1.5B) text model behind [SlmEngine]. If the model's JSON
 * cannot be parsed the rule reader gets a turn, so a bad generation never ends the flow.
 */
class CompactLlmQuestionEngine(
    private val engine: SlmEngine,
    private val rules: RulesQuestionEngine = RulesQuestionEngine(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) : VisionQuestionEngine {
    override val tier = ReaderTier.OCR_COMPACT_LLM
    override val isLoaded: Boolean get() = engine.isLoaded
    override suspend fun load(): SlmLoadReport = engine.load()

    override suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?): ExtractionResult {
        val t0 = clockMs()
        val ocr = request.ocrText
        if (ocr.isNullOrBlank()) return ExtractionResult(null, tier, failure = "no OCR text to read", latencyMs = clockMs() - t0)
        val raw = try {
            engine.generate(SlmPrompt(NcertPrompts.SYSTEM, NcertPrompts.user(ocr), CoachLanguage.ENGLISH)).text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ExtractionResult(null, tier, failure = "model error: ${e::class.simpleName}: ${e.message}", latencyMs = clockMs() - t0)
        }
        return when (val parsed = VlmJsonParser.parse(raw)) {
            is VlmParseResult.Ok -> ExtractionResult(parsed.spec.copy(source = "compact-llm", questionText = ocr), tier, raw, parsed.warnings, latencyMs = clockMs() - t0)
            is VlmParseResult.Failed -> ExtractionResult(null, tier, raw, failure = parsed.reason, latencyMs = clockMs() - t0)
        }
    }

    override fun close() = engine.close()
}

/**
 * Tries readers best-first and stops at the first usable spec. A reader that throws, times out or
 * returns unparsable text is skipped (and reported), so an unsupported or crashed model degrades to
 * the next tier instead of ending the flow. Each engine is closed as soon as it is done, so only one
 * reader holds memory at a time.
 */
class QuestionReaderChain(private val readers: List<() -> VisionQuestionEngine>, private val telemetry: CoachTelemetry = InMemoryCoachTelemetry()) {
    data class Outcome(val result: ExtractionResult, val attempts: List<ExtractionResult>)

    suspend fun read(request: QuestionSolveRequest, imageBytes: ByteArray?): Outcome {
        val attempts = mutableListOf<ExtractionResult>()
        for (make in readers) {
            val engine = make()
            val r = try {
                if (!engine.isLoaded) engine.load()
                engine.extract(request, imageBytes)
            } catch (e: CancellationException) {
                engine.close(); throw e
            } catch (e: Exception) {
                ExtractionResult(null, engine.tier, failure = "${e::class.simpleName}: ${e.message}")
            } finally {
                runCatching { engine.close() }
            }
            attempts += r
            if (r.spec != null) return Outcome(r, attempts)
            telemetry.onFallback(FallbackReason.MODEL_ERROR, "${r.tier} could not read the question: ${r.failure}")
        }
        val last = attempts.lastOrNull() ?: ExtractionResult(null, ReaderTier.OCR_RULES, failure = "no readers configured")
        return Outcome(last, attempts)
    }
}
