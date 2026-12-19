package com.prayoglens.predict.handoff

import android.app.ActivityManager
import android.content.Context
import com.prayoglens.slm.DeviceMemory

/** Reads RAM from `ActivityManager`; feeds [com.prayoglens.slm.SlmMemoryPolicy] at startup and before the model loads. */
class AndroidMemoryProbe(context: Context) {
    private val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    fun read(): DeviceMemory {
        val info = ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
        return DeviceMemory(
            totalBytes = info.totalMem,
            availableBytes = info.availMem,
            systemLowMemory = info.lowMemory,
            lowRamDevice = activity.isLowRamDevice,
        )
    }
}
