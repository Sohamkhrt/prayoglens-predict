package com.prayoglens.predict

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import android.content.pm.ApplicationInfo
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.session.SessionViewModel
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.SessionApp

class MainActivity : ComponentActivity() {

    private val vm: SessionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleDebugExtras()
        setContent {
            LabTheme { SessionApp(vm) }
        }
    }

    /**
     * Test-harness hooks, honoured in debuggable builds only, so a release APK can't be remote-driven:
     * `--ez hud true` shows the profiling HUD; `--ei stress_cycles N [--es stress_experiment bounce|pendulum]`
     * runs N Demo Replay cycles (see `scripts/stress_test_adb.sh`).
     */
    private fun handleDebugExtras() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        if (intent.getBooleanExtra("hud", false)) vm.monitor.setHudVisible(true)
        val cycles = intent.getIntExtra("stress_cycles", 0)
        if (cycles > 0) {
            val type = if (intent.getStringExtra("stress_experiment") == "pendulum") ExperimentType.DAMPED_PENDULUM else ExperimentType.BALL_BOUNCE
            vm.startStress(type, cycles)
        }
    }
}
