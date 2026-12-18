package com.prayoglens.predict

import android.Manifest
import com.prayoglens.predict.ui.permissionOutcomeNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionNoteTest {

    private val cam = Manifest.permission.CAMERA
    private val mic = Manifest.permission.RECORD_AUDIO

    @Test
    fun noNoteWhenEverythingIsGranted() {
        assertNull(permissionOutcomeNote(mapOf(cam to true, mic to true)))
    }

    @Test
    fun everyDenialNamesWhatIsMissingAndOffersDemoReplay() {
        val cases = mapOf(
            mapOf(cam to false, mic to true) to "camera",
            mapOf(cam to true, mic to false) to "microphone",
            mapOf(cam to false, mic to false) to "Camera and microphone",
        )
        for ((granted, named) in cases) {
            val note = requireNotNull(permissionOutcomeNote(granted))
            assertTrue(note, named in note)
            assertTrue(note, "Demo Replay Mode" in note)
            assertTrue(note, "Settings" in note)
            // Shame-free: the student did nothing wrong.
            assertFalse(note, Regex("(?i)wrong|fail|error").containsMatchIn(note))
        }
    }

    @Test
    fun onlyThePermissionsThatWereAskedAreJudged() {
        // A prompt that only asked for the microphone (camera already granted) and got it: no note.
        assertNull(permissionOutcomeNote(mapOf(mic to true)))
        assertEquals(permissionOutcomeNote(mapOf(cam to true, mic to false)), permissionOutcomeNote(mapOf(mic to false)))
    }
}
