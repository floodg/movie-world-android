package com.movieworld.android

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class VolumeKeysTest {
    private val tv = CastState(active = true, controllable = true, sessionId = "one")
    private val up = KeyEvent.KEYCODE_VOLUME_UP
    private val down = KeyEvent.KEYCODE_VOLUME_DOWN

    @Test fun playingPausedAndRepeatsRouteToCurrentTv() {
        var state = tv.copy(playing = true)
        val changes = mutableListOf<Pair<String, Int>>()
        val keys = VolumeKeyRouter({ state }, { true }) { session, step -> changes += session to step }
        assertTrue(keys.handle(up, KeyEvent.ACTION_DOWN))
        assertTrue(keys.handle(up, KeyEvent.ACTION_DOWN, repeat = 1))
        assertTrue(keys.handle(up, KeyEvent.ACTION_UP))
        state = state.copy(playing = false)
        assertTrue(keys.handle(down, KeyEvent.ACTION_DOWN))
        assertTrue(keys.handle(down, KeyEvent.ACTION_UP))
        assertEquals(listOf("one" to 1, "one" to 1, "one" to -1), changes)
    }

    @Test fun phonePreparingIdleBackgroundAndOtherKeysUseAndroid() {
        var state = tv
        var foreground = true
        val keys = VolumeKeyRouter({ state }, { foreground }) { _, _ -> fail("Unexpected TV command") }
        for (candidate in listOf(tv.copy(destination = PlaybackDestination.DEVICE),
            tv.copy(controllable = false), tv.copy(active = false), tv.copy(sessionId = ""))) {
            state = candidate
            assertFalse(keys.handle(up, KeyEvent.ACTION_DOWN))
            assertFalse(keys.handle(up, KeyEvent.ACTION_UP))
        }
        state = tv
        foreground = false
        assertFalse(keys.handle(up, KeyEvent.ACTION_DOWN))
        foreground = true
        assertFalse(keys.handle(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN))
    }

    @Test fun sessionChangeDuringHoldConsumesReleaseWithoutChangingNewTv() {
        var state = tv
        var changes = 0
        val keys = VolumeKeyRouter({ state }, { true }) { _, _ -> changes++ }
        assertTrue(keys.handle(up, KeyEvent.ACTION_DOWN))
        state = tv.copy(sessionId = "two")
        assertTrue(keys.handle(up, KeyEvent.ACTION_DOWN, repeat = 1))
        assertTrue(keys.handle(up, KeyEvent.ACTION_UP))
        assertEquals(1, changes)
        assertTrue(keys.handle(up, KeyEvent.ACTION_DOWN, cancelled = true))
        assertEquals(1, changes)
    }

    @Test fun holdStartedBeforeCastingIsNotHijackedAndBackgroundClearsOwnership() {
        var state = tv.copy(controllable = false)
        var foreground = true
        val keys = VolumeKeyRouter({ state }, { foreground }) { _, _ -> }
        assertFalse(keys.handle(up, KeyEvent.ACTION_DOWN))
        state = tv
        assertFalse(keys.handle(up, KeyEvent.ACTION_DOWN, repeat = 1))
        assertTrue(keys.handle(down, KeyEvent.ACTION_DOWN))
        foreground = false
        assertFalse(keys.handle(down, KeyEvent.ACTION_UP))
        foreground = true
        assertFalse(keys.handle(down, KeyEvent.ACTION_DOWN, repeat = 1))
    }
}
