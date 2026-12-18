package com.prayoglens.slm

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs a sideloaded Qwen2.5-1.5B-Instruct `.litertlm` model with Google's LiteRT-LM
 * (`com.google.ai.edge.litertlm:litertlm-android`). CPU backend: vision has been released by the
 * time this loads, and CPU is the one backend every phone has.
 *
 * Reports the load time it measured and the engine's own decode rate; when the engine gives none
 * the speed is left null rather than guessed.
 */
@OptIn(ExperimentalApi::class)
class LiteRtLmEngine(
    private val modelFile: File,
    private val cacheDir: String?,
    private val maxNumTokens: Int = 2048,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : SlmEngine {

    override val kind = CoachMode.ON_DEVICE_MODEL
    private val lock = Mutex()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadTimeMs = 0L

    override val isLoaded: Boolean get() = engine != null

    override suspend fun load(): SlmLoadReport = lock.withLock {
        if (engine != null) return@withLock SlmLoadReport(loadTimeMs)
        require(modelFile.isFile) { "Model file missing: ${modelFile.path}" }
        withContext(Dispatchers.Default) {
            ExperimentalFlags.enableBenchmark = true // exact decode token counts and rates
            val t0 = clockMs()
            val e = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.CPU(),
                    maxNumTokens = maxNumTokens,
                    cacheDir = cacheDir,
                ),
            )
            e.initialize()
            engine = e
            loadTimeMs = clockMs() - t0
        }
        SlmLoadReport(loadTimeMs)
    }

    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration = lock.withLock {
        val e = checkNotNull(engine) { "load() must finish before generate()" }
        withContext(Dispatchers.Default) {
            dropConversation()
            val conv = e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(prompt.system),
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.4),
                ),
            )
            conversation = conv
            val out = StringBuilder()
            val t0 = clockMs()
            conv.sendMessageAsync(prompt.user).collect { message ->
                val piece = message.toString()
                out.append(piece)
                onChunk(piece)
            }
            val bench = runCatching { conv.getBenchmarkInfo() }.getOrNull()
            val rate = bench?.lastDecodeTokensPerSecond?.takeIf { it > 0.0 }
            SlmGeneration(
                text = out.toString(),
                elapsedMs = clockMs() - t0,
                tokenCount = bench?.lastDecodeTokenCount?.takeIf { rate != null },
                tokensPerSecond = rate,
                tokensExact = rate != null,
            )
        }
    }

    override fun resetConversation() = dropConversation()

    override fun close() {
        dropConversation()
        runCatching { engine?.close() }
        engine = null
    }

    private fun dropConversation() {
        runCatching { conversation?.close() }
        conversation = null
    }
}
