package com.prayoglens.predict.metrics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.provider.Settings
import android.app.ActivityManager
import com.prayoglens.predict.handoff.ProcessMemory
import com.prayoglens.slm.DeviceMemory

/** Real readings: the numbers on the HUD and in logcat come from these calls, nothing is estimated. */
class AndroidDeviceProbe(private val context: Context) : DeviceProbe {

    override fun nativeHeapBytes(): Long = Debug.getNativeHeapAllocatedSize()

    override fun dalvikHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    override fun rssKb(): Long? = ProcessMemory.rssKb()

    override fun thermalName(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "UNSUPPORTED"
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN"
        }
    }

    override fun hasInternetPermission(): Boolean =
        context.packageManager.checkPermission(Manifest.permission.INTERNET, context.packageName) == PackageManager.PERMISSION_GRANTED

    override fun airplaneMode(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    /** Total and currently available RAM from the system, used to pick a reader model that will not be killed. */
    fun deviceMemory(): DeviceMemory {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return DeviceMemory(totalMb = info.totalMem / (1024 * 1024), availableMb = info.availMem / (1024 * 1024), lowMemory = info.lowMemory)
    }
}
