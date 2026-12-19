package com.prayoglens.slm

import java.io.File

/**
 * Finds the sideloaded model. Put a Qwen2.5-1.5B-Instruct `.litertlm` file in the app's external
 * files folder (`/Android/data/<package>/files/models/`); the first `*.litertlm` found is used. Files with `vlm` in the name are multimodal readers for
 * scanned questions ([ReaderTierPolicy]) and are never loaded as the coach.
 */
object ModelLocator {
    const val EXTENSION = "litertlm"
    internal const val MIN_BYTES = 50L * 1024 * 1024

    fun find(modelsDir: File?): File? {
        if (modelsDir == null || !modelsDir.isDirectory) return null
        return modelsDir.listFiles { f -> f.isFile && f.extension.equals(EXTENSION, true) && f.length() >= MIN_BYTES && !f.name.contains("vlm", ignoreCase = true) }
            ?.minByOrNull { it.name }
    }
}
