package com.prayoglens.slm

/**
 * One reading of the phone's memory. On Android this comes from `ActivityManager.getMemoryInfo()`
 * and `ActivityManager.isLowRamDevice()`; tests build it directly.
 *
 * @property totalBytes RAM the kernel can use (`MemoryInfo.totalMem`). A phone sold as "4 GB"
 *   usually reports a few hundred MB less than 4 GiB, because firmware and the GPU keep some.
 * @property availableBytes memory the system could give apps right now (`MemoryInfo.availMem`).
 * @property systemLowMemory the system already considers itself low on memory (`MemoryInfo.lowMemory`).
 * @property lowRamDevice the phone is an Android Go / low-RAM build (`isLowRamDevice()`).
 */
data class DeviceMemory(
    val totalBytes: Long,
    val availableBytes: Long,
    val systemLowMemory: Boolean = false,
    val lowRamDevice: Boolean = false,
)

/** What the app decided at startup about the on-device model. */
data class SlmStartupDecision(
    /** True only when the model file exists and the phone has room for it. */
    val loadModel: Boolean,
    /** [FallbackReason.NONE] when [loadModel]; otherwise why the template coach answers. */
    val reason: FallbackReason,
    /** One plain line for logcat, with the numbers that decided it. */
    val detail: String,
)

/** Answers "is there free memory for the model right now?" just before it loads. Null = yes. */
fun interface MemoryGate {
    fun blockReason(): String?
}

/**
 * Keeps phones with 2–3 GB of RAM on the grounded template coach (CLAUDE.md rule 4: graceful
 * degradation). The physics, the camera, audio timing and the template coach all keep working;
 * only the optional on-device language model is skipped.
 *
 * Two checks, both pure so they can be unit-tested:
 * - [atStartup] runs once when the app starts. It skips the model on Android Go phones, on phones
 *   whose total RAM is under [minTotalBytes], when the system already reports low memory, and when
 *   free memory is already below what the model needs.
 * - [beforeLoad] runs right before the model loads (after the camera and tracker were released,
 *   rule 3). Free memory changes while the app runs, so it is checked again at the moment it matters.
 *
 * The model needs roughly its file size in RAM once loaded (the weights are mapped from the file)
 * plus working memory for the conversation; [headroomBytes] covers the latter and leaves room for
 * the rest of the app so the system doesn't kill it.
 */
class SlmMemoryPolicy(
    /**
     * Phones sold as 4 GB usually report about 3.6–3.8 GiB; 3 GB phones about 2.7–2.9 GiB. 3.3 GiB
     * sits between the two, so 2–3 GB phones are skipped and 4 GB phones may still try.
     */
    val minTotalBytes: Long = 3_300L * MIB,
    /** Free memory kept on top of the model file size: kv-cache, activations and the rest of the app. */
    val headroomBytes: Long = 768L * MIB,
) {

    /** Free memory the model needs before it may load. */
    fun requiredFreeBytes(modelFileBytes: Long): Long = modelFileBytes + headroomBytes

    fun atStartup(memory: DeviceMemory, modelFileBytes: Long?): SlmStartupDecision {
        val numbers = "total ${mib(memory.totalBytes)} MiB, free ${mib(memory.availableBytes)} MiB"
        if (modelFileBytes == null) {
            return SlmStartupDecision(false, FallbackReason.MODEL_NOT_INSTALLED, "no model file ($numbers)")
        }
        val need = requiredFreeBytes(modelFileBytes)
        val tooSmall = when {
            memory.lowRamDevice -> "Android Go / low-RAM phone"
            memory.totalBytes < minTotalBytes -> "total RAM under ${mib(minTotalBytes)} MiB"
            memory.systemLowMemory -> "system reports low memory"
            memory.availableBytes < need -> "free memory under the ${mib(need)} MiB the model needs"
            else -> null
        }
        return if (tooSmall != null) {
            SlmStartupDecision(false, FallbackReason.LOW_MEMORY, "$tooSmall ($numbers, model ${mib(modelFileBytes)} MiB)")
        } else {
            SlmStartupDecision(true, FallbackReason.NONE, "model fits ($numbers, model ${mib(modelFileBytes)} MiB)")
        }
    }

    /** Null when the model may load now; otherwise a short reason for the log. */
    fun beforeLoad(memory: DeviceMemory, modelFileBytes: Long): String? {
        val need = requiredFreeBytes(modelFileBytes)
        return when {
            memory.systemLowMemory -> "system reports low memory (free ${mib(memory.availableBytes)} MiB)"
            memory.availableBytes < need -> "free ${mib(memory.availableBytes)} MiB, model needs ${mib(need)} MiB"
            else -> null
        }
    }

    /** A [MemoryGate] that reads [memory] each time it is asked. */
    fun gate(modelFileBytes: Long, memory: () -> DeviceMemory): MemoryGate =
        MemoryGate { beforeLoad(memory(), modelFileBytes) }

    companion object {
        const val MIB = 1024L * 1024L
        private fun mib(bytes: Long): Long = bytes / MIB
    }
}
