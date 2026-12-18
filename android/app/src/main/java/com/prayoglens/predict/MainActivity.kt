package com.prayoglens.predict

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.prayoglens.predict.session.SessionViewModel
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.SessionApp

class MainActivity : ComponentActivity() {

    private val vm: SessionViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            LabTheme { SessionApp(vm) }
        }
    }
}
