package com.prayoglens.vision

/**
 * Tries inference backends in priority order and keeps the first that loads the model *and*
 * survives a warm-up inference:
 *
 * 1. Qualcomm QNN delegate on the Hexagon NPU (HTP) — `NPU`
 * 2. LiteRT GPU delegate — `GPU`
 * 3. LiteRT CPU with multi-threaded XNNPACK — `CPU_XNNPACK`
 *
 * If every attempt fails (or there is no model at all) the result is `CV_FALLBACK` and the tracker
 * runs [CvBlobDetector] alone, so a capture session can never deadlock waiting for a model.
 *
 * The attempts themselves are injected: [LiteRtBackends.attempts] builds the real ones on device,
 * and unit tests pass plain-Kotlin attempts to exercise the cascade.
 */
class DelegateSelector(private val attempts: List<Attempt>) {

    /** One backend to try. [open] must either return a ready runner or throw. */
    class Attempt(val delegate: ActiveDelegate, val open: () -> ModelRunner)

    data class Failure(val delegate: ActiveDelegate, val reason: String)

    class Selection(
        val runner: ModelRunner?,
        val failures: List<Failure>,
    ) {
        val active: ActiveDelegate get() = runner?.delegate ?: ActiveDelegate.CV_FALLBACK

        /** One line for the HackTracker HUD, e.g. "GPU (NPU: no HTP runtime)". */
        val hudLine: String
            get() = buildString {
                append(active.hudLabel)
                if (failures.isNotEmpty()) {
                    append(" (")
                    append(failures.joinToString("; ") { "${it.delegate.hudLabel}: ${it.reason}" })
                    append(')')
                }
            }
    }

    fun select(): Selection {
        val failures = ArrayList<Failure>()
        for (attempt in attempts) {
            val runner = try {
                attempt.open()
            } catch (e: Throwable) {
                // UnsatisfiedLinkError / IllegalArgumentException from native delegate setup are
                // expected on devices without that hardware; record why and fall through.
                if (e is VirtualMachineError && e !is OutOfMemoryError) throw e
                failures += Failure(attempt.delegate, e.message?.take(80) ?: e.javaClass.simpleName)
                continue
            }
            if (runner.delegate != attempt.delegate) {
                runner.close()
                failures += Failure(attempt.delegate, "runner reported ${runner.delegate.hudLabel}")
                continue
            }
            return Selection(runner, failures)
        }
        return Selection(null, failures)
    }
}
