package com.prayoglens.predict.handoff

import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.session.CoachGateway
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachReply
import com.prayoglens.slm.GuardedCoach
import java.io.File

/**
 * Two-phase staged memory handoff (CLAUDE.md rule 3). Vision and the language model never hold
 * memory at the same time:
 *
 * 1. [releaseVision]: unbind CameraX (stops `ImageAnalysis`) → close the tracker and its LiteRT
 *    interpreter/delegate → GC hint → log the Phase A resident set size.
 * 2. [coach]: refuses to run unless step 1 finished, then runs the model and logs Phase B RSS.
 * 3. [onRetest]: release the model's kv-cache so the next run starts clean.
 *
 * Every step is recorded in [log] with a timestamp and the process RSS (null off-device).
 */
class PhaseHandoffCoordinator(
    private val unbindCamera: suspend () -> Unit,
    private val closeTracker: () -> Unit,
    private val coach: GuardedCoach,
    private val gcHint: () -> Unit = { System.gc() },
    private val rssKb: () -> Long? = ProcessMemory::rssKb,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val report: (Record) -> Unit = {},
) : VisionGate, CoachGateway, ScanPhaseGate {

    enum class Step {
        UNBIND_CAMERA, CLOSE_TRACKER, GC_HINT, PHASE_A_RSS, SLM_GENERATE, PHASE_B_RSS, SLM_RELEASE_KV, SLM_UNLOAD,

        /** Scan a question: the reader model (VLM / compact LLM) is about to load, after vision and OCR were released. */
        SCAN_READER_LOAD, SCAN_READER_UNLOAD, SCAN_ANIMATION_START,
    }

    data class Record(val step: Step, val atMs: Long, val rssKb: Long?)

    private val _log = mutableListOf<Record>()
    val log: List<Record> get() = synchronized(_log) { _log.toList() }

    @Volatile var visionReleased = false
        private set

    private fun note(step: Step, withRss: Boolean = false) {
        val r = Record(step, clockMs(), if (withRss) rssKb() else null)
        synchronized(_log) { _log += r }
        report(r)
    }

    /** RSS (KiB) right after vision was released: the Phase A figure. */
    val phaseARssKb: Long? get() = log.lastOrNull { it.step == Step.PHASE_A_RSS }?.rssKb

    /** RSS (KiB) after the model finished: the Phase B figure. */
    val phaseBRssKb: Long? get() = log.lastOrNull { it.step == Step.PHASE_B_RSS }?.rssKb

    override suspend fun releaseVision() {
        unbindCamera()
        note(Step.UNBIND_CAMERA)
        closeTracker()
        note(Step.CLOSE_TRACKER)
        gcHint()
        note(Step.GC_HINT)
        note(Step.PHASE_A_RSS, withRss = true)
        visionReleased = true
    }

    override suspend fun coach(payload: SocraticPromptPayload, language: CoachLanguage): CoachReply {
        check(visionReleased) { "Vision must be released before the language model runs" }
        note(Step.SLM_GENERATE)
        val reply = coach.coach(payload, language)
        note(Step.PHASE_B_RSS, withRss = true)
        return reply
    }

    /**
     * Scan a question, rule 3: CameraX, the live tracker and the OCR recognizer must all be closed
     * before a reader model's weights are mapped. Releases the lab's vision if it is still held.
     */
    override suspend fun beforeReaderModelLoad() {
        if (!visionReleased) releaseVision()
        note(Step.SCAN_READER_LOAD, withRss = true)
    }

    /** The reader model was closed; its weights are gone before the animation runs. */
    override fun afterReaderModelClosed() {
        gcHint()
        note(Step.SCAN_READER_UNLOAD, withRss = true)
    }

    /** Animation playback starts with no vision and no model resident; the RSS here is the figure to watch. */
    override fun animationStarts() {
        note(Step.SCAN_ANIMATION_START, withRss = true)
    }

    override fun onRetest() {
        coach.releaseKvCache()
        note(Step.SLM_RELEASE_KV)
        visionReleased = false
    }

    override fun onEnd() {
        coach.close()
        note(Step.SLM_UNLOAD)
        visionReleased = false
    }
}

/** Resident memory of this process, from `/proc/self/status` (Linux/Android only). */
object ProcessMemory {
    fun rssKb(status: File = File("/proc/self/status")): Long? = runCatching {
        status.useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }?.filter { it.isDigit() }?.toLongOrNull()
        }
    }.getOrNull()
}

/** What the scan-a-question pipeline needs from the memory handoff. */
interface ScanPhaseGate {
    suspend fun beforeReaderModelLoad()
    fun afterReaderModelClosed()
    fun animationStarts()
}
