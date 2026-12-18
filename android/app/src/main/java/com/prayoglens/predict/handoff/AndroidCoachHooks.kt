package com.prayoglens.predict.handoff

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.prayoglens.slm.CoachTelemetry
import com.prayoglens.slm.FallbackReason
import com.prayoglens.slm.GuardrailCatch
import com.prayoglens.slm.ThermalGate

/** Critical thermal status (API 29+) switches the coach to the grounded template. */
class AndroidThermalGate(context: Context) : ThermalGate {
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    override fun isCritical(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL
}

/** Guardrail catches and fallbacks go to Logcat under tag `PrayogCoach` (and the HackTracker HUD later). */
class LogcatCoachTelemetry : CoachTelemetry {
    override fun onGuardrailCatch(catch: GuardrailCatch) {
        Log.w(TAG, "guardrail ${catch.reason} blocked ${catch.offending}: ${catch.modelText.take(200)}")
    }

    override fun onFallback(reason: FallbackReason, detail: String) {
        Log.i(TAG, "template coach used: $reason ($detail)")
    }

    private companion object { const val TAG = "PrayogCoach" }
}
