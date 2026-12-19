package com.prayoglens.slm

import java.io.File

/** What the phone has to give the reader right now. Megabytes. */
data class DeviceMemory(val totalMb: Long, val availableMb: Long, val lowMemory: Boolean = false)

data class ReaderChoice(val tier: ReaderTier, val file: File?, val reason: String)

/**
 * Picks the best reader the phone can hold without risking an out-of-memory kill, and says why.
 *
 * Files are found in the app's models folder by name: a multimodal model has `vlm` in its file name
 * (for example `ncert-vlm-q4.litertlm`), a compact text model is any other `.litertlm` file.
 *
 * Rules (all sizes are the model file's size; a loaded model needs about 1.3x that plus 300 MB of runtime):
 * - 2-3 GB phones (total RAM under 3.5 GB) or the system's low-memory flag: rule reader only.
 * - 3.5-5.9 GB: compact text model if present and it fits, else rules.
 * - 6 GB and up: VLM if present and it fits, else compact if it fits, else rules.
 */
object ReaderTierPolicy {
    const val VLM_MIN_TOTAL_MB = 5_800L
    const val COMPACT_MIN_TOTAL_MB = 3_500L
    private const val OVERHEAD_FACTOR = 1.3
    private const val RUNTIME_MB = 300L
    /** The app's own steady footprint plus the OS's headroom, left untouched. */
    private const val RESERVE_MB = 700L

    fun requiredMb(file: File): Long = (file.length() / (1024 * 1024) * OVERHEAD_FACTOR).toLong() + RUNTIME_MB

    fun models(dir: File?): List<File> {
        if (dir == null || !dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.extension.equals(ModelLocator.EXTENSION, true) && f.length() >= ModelLocator.MIN_BYTES }
            ?.sortedBy { it.name }.orEmpty()
    }

    fun isVlm(f: File) = f.name.contains("vlm", ignoreCase = true)

    fun choose(dir: File?, mem: DeviceMemory): ReaderChoice {
        val files = models(dir)
        val vlm = files.firstOrNull { isVlm(it) }
        val compact = files.firstOrNull { !isVlm(it) }
        if (mem.lowMemory || mem.totalMb < COMPACT_MIN_TOTAL_MB) {
            return ReaderChoice(ReaderTier.OCR_RULES, null, if (mem.lowMemory) "system reports low memory" else "${mem.totalMb} MB total RAM is below the ${COMPACT_MIN_TOTAL_MB} MB needed for any model")
        }
        val budget = mem.availableMb - RESERVE_MB
        if (vlm != null && mem.totalMb >= VLM_MIN_TOTAL_MB) {
            if (requiredMb(vlm) <= budget) return ReaderChoice(ReaderTier.VLM, vlm, "VLM needs about ${requiredMb(vlm)} MB, ${budget} MB free")
        }
        if (compact != null && requiredMb(compact) <= budget) {
            val why = if (vlm != null) "VLM does not fit or the phone is under ${VLM_MIN_TOTAL_MB} MB total" else "no VLM installed"
            return ReaderChoice(ReaderTier.OCR_COMPACT_LLM, compact, "$why; compact model needs about ${requiredMb(compact)} MB")
        }
        val why = when {
            vlm == null && compact == null -> "no model file installed"
            else -> "installed model does not fit in the ${budget.coerceAtLeast(0)} MB that is free"
        }
        return ReaderChoice(ReaderTier.OCR_RULES, null, why)
    }
}
