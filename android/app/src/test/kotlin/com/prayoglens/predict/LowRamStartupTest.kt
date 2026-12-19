package com.prayoglens.predict

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prayoglens.predict.handoff.AndroidMemoryProbe
import com.prayoglens.slm.FallbackReason
import com.prayoglens.slm.SlmMemoryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The startup memory check on Android: [AndroidMemoryProbe] reads `ActivityManager` (shadowed by
 * Robolectric) and [SlmMemoryPolicy] keeps 2–3 GB phones on the template coach.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LowRamStartupTest {
    private val mib = SlmMemoryPolicy.MIB
    private val modelBytes = 1_500L * mib
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val activityManager = context.getSystemService(ActivityManager::class.java)

    private fun phone(totalMib: Long, freeMib: Long, low: Boolean = false, goEdition: Boolean = false) {
        val shadow = shadowOf(activityManager)
        shadow.setMemoryInfo(
            ActivityManager.MemoryInfo().apply {
                totalMem = totalMib * mib
                availMem = freeMib * mib
                lowMemory = low
            },
        )
        shadow.setIsLowRamDevice(goEdition)
    }

    @Test
    fun probeReportsWhatActivityManagerSays() {
        phone(totalMib = 2_800, freeMib = 1_100, low = true, goEdition = true)
        val m = AndroidMemoryProbe(context).read()
        assertEquals(2_800L * mib, m.totalBytes)
        assertEquals(1_100L * mib, m.availableBytes)
        assertTrue(m.systemLowMemory)
        assertTrue(m.lowRamDevice)
    }

    @Test
    fun threeGigabytePhoneSkipsTheModelAtStartup() {
        phone(totalMib = 2_800, freeMib = 1_300)
        val d = SlmMemoryPolicy().atStartup(AndroidMemoryProbe(context).read(), modelBytes)
        assertFalse(d.loadModel)
        assertEquals(FallbackReason.LOW_MEMORY, d.reason)
    }

    @Test
    fun androidGoPhoneSkipsTheModelAtStartup() {
        phone(totalMib = 3_900, freeMib = 2_600, goEdition = true)
        val d = SlmMemoryPolicy().atStartup(AndroidMemoryProbe(context).read(), modelBytes)
        assertFalse(d.loadModel)
        assertEquals(FallbackReason.LOW_MEMORY, d.reason)
    }

    @Test
    fun eightGigabytePhoneLoadsTheModelAndTheGateFollowsFreeMemory() {
        phone(totalMib = 7_600, freeMib = 4_000)
        val policy = SlmMemoryPolicy()
        val probe = AndroidMemoryProbe(context)
        assertTrue(policy.atStartup(probe.read(), modelBytes).loadModel)

        val gate = policy.gate(modelBytes, probe::read)
        assertNull(gate.blockReason())
        phone(totalMib = 7_600, freeMib = 1_200) // other apps took memory while the student was measuring
        assertEquals("free 1200 MiB, model needs 2268 MiB", gate.blockReason())
    }
}
