package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.session.KeyValueStore
import com.prayoglens.predict.session.UserPrefs
import com.prayoglens.slm.CoachLanguage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull

private class MapStore(val map: MutableMap<String, String> = mutableMapOf()) : KeyValueStore {
    override fun getString(key: String) = map[key]
    override fun putString(key: String, value: String) { map[key] = value }
}

class UserPrefsTest {
    @Test
    fun `a fresh install has no saved choices`() {
        val saved = UserPrefs(MapStore()).load()
        assertNull(saved.language)
        assertNull(saved.demoMode)
        assertNull(saved.experiment)
    }

    @Test
    fun `choices survive a restart`() {
        val store = MapStore()
        UserPrefs(store).save(CoachLanguage.HINDI, demoMode = false, experiment = ExperimentType.DAMPED_PENDULUM)
        val saved = UserPrefs(store).load()
        assertEquals(CoachLanguage.HINDI, saved.language)
        assertEquals(false, saved.demoMode)
        assertEquals(ExperimentType.DAMPED_PENDULUM, saved.experiment)
    }

    @Test
    fun `corrupt values fall back to defaults instead of crashing`() {
        val store = MapStore(mutableMapOf("language" to "klingon", "demo_mode" to "maybe", "experiment" to "BALL_FALL"))
        val saved = UserPrefs(store).load()
        assertNull(saved.language)
        assertNull(saved.demoMode)
        assertNull(saved.experiment)
    }
}
