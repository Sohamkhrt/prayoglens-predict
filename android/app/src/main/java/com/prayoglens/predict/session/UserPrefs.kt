package com.prayoglens.predict.session

import android.content.Context
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.slm.CoachLanguage

/** Minimal string store so the choice logic can be tested on the JVM without Android. */
interface KeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
}

class SharedPreferencesStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("prayoglens_user_prefs", Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
}

/** What the student chose last time: coach language, demo vs live mode and experiment. Stays on the device. */
data class SavedChoices(
    val language: CoachLanguage?,
    val demoMode: Boolean?,
    val experiment: ExperimentType?,
)

class UserPrefs(private val store: KeyValueStore) {
    /** Unknown or corrupt values read as "no saved choice", so the app falls back to its defaults. */
    fun load(): SavedChoices = SavedChoices(
        language = store.getString(LANGUAGE)?.let { tag -> CoachLanguage.entries.firstOrNull { it.tag == tag } },
        demoMode = store.getString(DEMO)?.let { it.toBooleanStrictOrNull() },
        experiment = store.getString(EXPERIMENT)?.let { name -> ExperimentType.entries.firstOrNull { it.name == name } },
    )

    fun save(language: CoachLanguage, demoMode: Boolean, experiment: ExperimentType) {
        store.putString(LANGUAGE, language.tag)
        store.putString(DEMO, demoMode.toString())
        store.putString(EXPERIMENT, experiment.name)
    }

    private companion object {
        const val LANGUAGE = "language"
        const val DEMO = "demo_mode"
        const val EXPERIMENT = "experiment"
    }
}
