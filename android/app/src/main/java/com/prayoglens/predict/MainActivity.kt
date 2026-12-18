package com.prayoglens.predict

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase

/**
 * Part 0 shell: proves the Compose + contracts wiring builds. The real session UI
 * (state machine, AR overlay, Demo Replay Mode) lands in Part 3.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "PrayogLens Predict",
                            style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier.semantics { contentDescription = "PrayogLens Predict" },
                        )
                        Text("Your Intuition vs. Nature")
                        Text("Experiments: " + ExperimentType.entries.joinToString { it.name })
                        Text("Session phase: " + SessionPhase.IDLE.name)
                    }
                }
            }
        }
    }
}
