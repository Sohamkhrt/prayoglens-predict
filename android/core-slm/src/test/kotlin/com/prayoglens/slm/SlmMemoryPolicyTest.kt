package com.prayoglens.slm

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val MIB = SlmMemoryPolicy.MIB
private const val GIB = 1024L * MIB

/** A Qwen2.5-1.5B `.litertlm` file is in the 1–1.6 GB range depending on quantisation. */
private const val MODEL_BYTES = 1_500L * MIB

/** Counts loads so a test can prove the model never loaded. */
private class CountingEngine(private val answer: String) : SlmEngine {
    override val kind = CoachMode.ON_DEVICE_MODEL
    var loads = 0; private set
    override var isLoaded = false; private set
    override suspend fun load(): SlmLoadReport { loads++; isLoaded = true; return SlmLoadReport(900) }
    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit) = SlmGeneration(answer, 500, 30, 15.0, true)
    override fun resetConversation() = Unit
    override fun close() { isLoaded = false }
}

class SlmMemoryPolicyTest {
    private val policy = SlmMemoryPolicy()

    // Typical totalMem readings: phones lose a few hundred MB of their advertised RAM to firmware.
    private val twoGbPhone = DeviceMemory(totalBytes = 1_850L * MIB, availableBytes = 700L * MIB)
    private val threeGbPhone = DeviceMemory(totalBytes = 2_800L * MIB, availableBytes = 1_200L * MIB)
    private val fourGbPhone = DeviceMemory(totalBytes = 3_700L * MIB, availableBytes = 2_400L * MIB)
    private val eightGbPhone = DeviceMemory(totalBytes = 7_600L * MIB, availableBytes = 4_500L * MIB)

    @Test
    fun twoAndThreeGigabytePhonesSkipTheModelAtStartup() {
        for (phone in listOf(twoGbPhone, threeGbPhone)) {
            val d = policy.atStartup(phone, MODEL_BYTES)
            assertFalse(d.loadModel, "skipped on ${phone.totalBytes / MIB} MiB")
            assertEquals(FallbackReason.LOW_MEMORY, d.reason)
            assertTrue(d.detail.startsWith("total RAM under 3300 MiB"), d.detail)
        }
    }

    @Test
    fun fourAndEightGigabytePhonesKeepTheModel() {
        for (phone in listOf(fourGbPhone, eightGbPhone)) {
            val d = policy.atStartup(phone, MODEL_BYTES)
            assertTrue(d.loadModel, d.detail)
            assertEquals(FallbackReason.NONE, d.reason)
        }
    }

    @Test
    fun androidGoPhonesSkipTheModelWhateverTheyReport() {
        val d = policy.atStartup(eightGbPhone.copy(lowRamDevice = true), MODEL_BYTES)
        assertFalse(d.loadModel)
        assertEquals(FallbackReason.LOW_MEMORY, d.reason)
        assertTrue(d.detail.startsWith("Android Go"), d.detail)
    }

    @Test
    fun aPhoneAlreadyLowOnMemoryAtStartupSkipsTheModel() {
        val low = policy.atStartup(fourGbPhone.copy(systemLowMemory = true), MODEL_BYTES)
        assertEquals(FallbackReason.LOW_MEMORY, low.reason)
        assertTrue(low.detail.startsWith("system reports low memory"))

        val busy = policy.atStartup(fourGbPhone.copy(availableBytes = 1_800L * MIB), MODEL_BYTES)
        assertFalse(busy.loadModel)
        assertTrue(busy.detail.startsWith("free memory under the 2268 MiB"), busy.detail)
    }

    @Test
    fun withoutAModelFileTheReasonStaysNotInstalledEvenOnASmallPhone() {
        val d = policy.atStartup(twoGbPhone, modelFileBytes = null)
        assertFalse(d.loadModel)
        assertEquals(FallbackReason.MODEL_NOT_INSTALLED, d.reason)
    }

    @Test
    fun thresholdsSitExactlyAtTheirLimits() {
        val atLimit = DeviceMemory(totalBytes = 3_300L * MIB, availableBytes = policy.requiredFreeBytes(MODEL_BYTES))
        assertTrue(policy.atStartup(atLimit, MODEL_BYTES).loadModel)
        assertFalse(policy.atStartup(atLimit.copy(totalBytes = 3_300L * MIB - 1), MODEL_BYTES).loadModel)
        assertFalse(policy.atStartup(atLimit.copy(availableBytes = atLimit.availableBytes - 1), MODEL_BYTES).loadModel)
        assertEquals(MODEL_BYTES + 768L * MIB, policy.requiredFreeBytes(MODEL_BYTES))
    }

    @Test
    fun beforeLoadOnlyLooksAtFreeMemoryNow() {
        assertNull(policy.beforeLoad(fourGbPhone, MODEL_BYTES))
        assertEquals(
            "free 1000 MiB, model needs 2268 MiB",
            policy.beforeLoad(fourGbPhone.copy(availableBytes = 1_000L * MIB), MODEL_BYTES),
        )
        assertTrue(policy.beforeLoad(eightGbPhone.copy(systemLowMemory = true), MODEL_BYTES)!!.startsWith("system reports low memory"))
    }

    @Test
    fun theGateReadsMemoryFreshEachTime() {
        var free = 4L * GIB
        val gate = policy.gate(MODEL_BYTES) { eightGbPhone.copy(availableBytes = free) }
        assertNull(gate.blockReason())
        free = 1L * GIB
        assertEquals("free 1024 MiB, model needs 2268 MiB", gate.blockReason())
    }

    // ---- GuardedCoach wiring

    private val payload = TestResults.bouncePayload
    private val goodAnswer = "Nature kept 61% of the height each bounce. What happens to the gaps between bounces?"

    @Test
    fun aModelSkippedAtStartupIsReportedAsLowMemoryNotMissing() = runBlocking {
        val t = InMemoryCoachTelemetry()
        val c = GuardedCoach(model = null, noModelReason = FallbackReason.LOW_MEMORY, telemetry = t)
        val r = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, r.mode)
        assertEquals(FallbackReason.LOW_MEMORY, r.reason)
        assertEquals("Grounded template coach — this phone's memory is kept for the measurements", r.badge)
        assertEquals(listOf(FallbackReason.LOW_MEMORY to "model skipped at startup"), t.fallbacks)
        assertFalse(r.badge.contains("fail", ignoreCase = true) || r.badge.contains("wrong", ignoreCase = true))
    }

    @Test
    fun lowFreeMemoryAtLoadTimeKeepsTheModelUnloaded() = runBlocking {
        val engine = CountingEngine(goodAnswer)
        val t = InMemoryCoachTelemetry()
        var block: String? = "free 900 MiB, model needs 2268 MiB"
        val c = GuardedCoach(model = engine, memory = { block }, telemetry = t)

        val first = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(FallbackReason.LOW_MEMORY, first.reason)
        assertEquals(0, engine.loads)
        assertEquals(FallbackReason.LOW_MEMORY to "free 900 MiB, model needs 2268 MiB", t.fallbacks.single())

        // Memory freed up (e.g. another app closed): the next run loads the model.
        block = null
        val second = c.coach(payload, CoachLanguage.ENGLISH)
        assertEquals(FallbackReason.NONE, second.reason)
        assertEquals(1, engine.loads)

        // Once the weights are in memory the gate is not consulted again (Retest keeps weights).
        block = "free 200 MiB, model needs 2268 MiB"
        assertEquals(FallbackReason.NONE, c.coach(payload, CoachLanguage.ENGLISH).reason)
        assertEquals(1, engine.loads)
    }
}
