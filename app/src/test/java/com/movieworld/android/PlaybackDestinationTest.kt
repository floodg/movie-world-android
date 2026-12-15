package com.movieworld.android

import com.movieworld.android.ui.playLabel
import org.junit.Assert.*
import org.junit.Test

class PlaybackDestinationTest {
    @Test fun savedTvIsDefaultAtHomeAndAtMumsWithoutAPc() {
        assertEquals(PlaybackDestination.TV, defaultDestination(true))
        assertEquals(PlaybackDestination.DEVICE, defaultDestination(false))
        assertEquals(PlaybackDestination.TV, HomeConnectionState(wifi = true, tvAvailable = true).destination)
        assertEquals(PlaybackDestination.TV, HomeConnectionState(wifi = true, address = "http://192.168.1.2", tvAvailable = true).destination)
        assertEquals(PlaybackDestination.DEVICE, HomeConnectionState(tvAvailable = true).destination)
    }
    @Test fun noWifiAndMissingPcHaveUsablePhoneDefaults() {
        assertEquals(PlaybackDestination.DEVICE, HomeConnectionState().destination)
        assertEquals(PlaybackDestination.DEVICE, HomeConnectionState(wifi = true).destination)
        assertEquals(PlaybackDestination.DEVICE, HomeConnectionState(wifi = true, address = "http://192.168.1.2").destination)
    }
    @Test fun labelsIdentifyPhonePlaybackAndResume() {
        assertEquals("Play on this device", playLabel(0, PlaybackDestination.DEVICE))
        assertEquals("Resume on this device · 00:02:00", playLabel(120, PlaybackDestination.DEVICE))
        assertEquals("Play on TV", playLabel(0, PlaybackDestination.TV))
    }
}
