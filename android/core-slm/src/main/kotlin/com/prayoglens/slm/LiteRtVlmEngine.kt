package com.prayoglens.slm

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.SamplerConfig
import com.prayoglens.ncert.QuestionSolveRequest
import com.prayoglens.ncert.VlmJsonParser
import com.prayoglens.ncert.VlmParseResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Multimodal LiteRT-LM reader: a sideloaded quantized vision-language `.litertlm` model looks at the
 * photo and writes an [com.prayoglens.ncert.ExtractedProblemSpec] as JSON. It is a *reader*; the
 * numbers shown come from the deterministic solver, and any answer the model volunteers is only
 * compared against it.
 *
 * Memory (CLAUDE.md rule 3): [load] runs only after CameraX and the OCR recognizer are closed; the
 * image goes in as one downscaled JPEG (`maxNumImages = 1`); [close] frees the weights before the
 * animation player starts. CPU backends only, because the CPU is the one backend every phone has.
 *
 * NOT verified on a phone in this repository's CI: it needs a real model file. The prompt, JSON
 * contract and failure handling are covered by unit tests with a fake engine; see docs/BENCHMARKS.md.
 */
@OptIn(ExperimentalApi::class)
class LiteRtVlmEngine(
    private val modelFile: File,
    private val cacheDir: String?,
    private val maxNumTokens: Int = 2048,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : VisionQuestionEngine {

    override val tier = ReaderTier.VLM
    private val lock = Mutex()
    private var engine: Engine? = null
    private var loadMs = 0L

    override val isLoaded: Boolean get() = engine != null

    override suspend fun load(): SlmLoadReport = lock.withLock {
        if (engine != null) return@withLock SlmLoadReport(loadMs)
        require(modelFile.isFile) { "VLM file missing: ${modelFile.path}" }
        withContext(Dispatchers.Default) {
            val t0 = clockMs()
            val e = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.CPU(),
                    visionBackend = Backend.CPU(),
                    maxNumTokens = maxNumTokens,
                    maxNumImages = 1,
                    cacheDir = cacheDir,
                ),
            )
            e.initialize()
            engine = e
            loadMs = clockMs() - t0
        }
        SlmLoadReport(loadMs)
    }

    override suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?): ExtractionResult = lock.withLock {
        val e = checkNotNull(engine) { "load() must finish before extract()" }
        if (imageBytes == null || imageBytes.isEmpty()) {
            return@withLock ExtractionResult(null, tier, failure = "no image to read")
        }
        withContext(Dispatchers.Default) {
            val t0 = clockMs()
            val conv = e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(NcertPrompts.SYSTEM),
                    samplerConfig = SamplerConfig(topK = 10, topP = 0.8, temperature = 0.1),
                ),
            )
            try {
                val out = StringBuilder()
                conv.sendMessageAsync(Contents.of(Content.ImageBytes(imageBytes), Content.Text(NcertPrompts.user(request.ocrText)))).collect { out.append(it.toString()) }
                val raw = out.toString()
                when (val p = VlmJsonParser.parse(raw)) {
                    is VlmParseResult.Ok -> ExtractionResult(p.spec, tier, raw, p.warnings, latencyMs = clockMs() - t0)
                    is VlmParseResult.Failed -> ExtractionResult(null, tier, raw, failure = p.reason, latencyMs = clockMs() - t0)
                }
            } finally {
                runCatching { conv.close() }
            }
        }
    }

    override fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
