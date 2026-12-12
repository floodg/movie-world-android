package com.movieworld.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SavedTvReconnectTest {
    private val saved = SavedTv("uuid:living-room", "http://192.168.0.8/tv.xml", "Living room")
    private fun tv(id: String = saved.id, description: String = saved.description) =
        Renderer("Living room", id, description, "$description/control", "AVTransport")

    @Test fun reachableSavedTvAvoidsDiscovery() = runBlocking {
        val result = reconnectSavedTv(saved, { tv() }, { error("Unnecessary discovery") })
        assertEquals(saved.id, result?.id)
        assertEquals(saved.description, result?.description)
    }

    @Test fun changedAddressIsRecoveredByIdentity() = runBlocking {
        val moved = tv(description = "http://192.168.0.42/tv.xml")
        val result = reconnectSavedTv(saved, { error("Old address offline") }, { id ->
            assertEquals(saved.id, id)
            listOf(tv("uuid:other"), moved)
        })
        assertEquals(moved, result)
    }

    @Test fun differentTvAtSavedAddressNeverBecomesSelected() = runBlocking {
        assertNull(reconnectSavedTv(saved, { tv("uuid:other") }, { listOf(tv("uuid:other")) }))
    }

    @Test fun differentTvAtOldAddressStillAllowsFindingSavedTv() = runBlocking {
        val moved = tv(description = "http://192.168.0.42/tv.xml")
        assertEquals(moved, reconnectSavedTv(saved, { tv("uuid:other") }, { listOf(moved) }))
    }

    @Test fun unavailableTvCanBeRetriedWithoutLosingSelection() = runBlocking {
        assertNull(reconnectSavedTv(saved, { error("Offline") }, { error("Wi-Fi lost") }))
        assertEquals(tv(), reconnectSavedTv(saved, { tv() }, { emptyList() }))
    }

    @Test fun networkChangeCancellationDoesNotStartDiscovery() = runBlocking {
        var discovered = false
        try {
            reconnectSavedTv(saved, { throw CancellationException("Wi-Fi changed") }, { discovered = true; emptyList() })
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
        assertFalse(discovered)
    }

    @Test fun discoveryCancellationPropagates() = runBlocking {
        try {
            reconnectSavedTv(saved, { error("Offline") }, { throw CancellationException("Selection changed") })
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun statusDistinguishesSavedFromConnected() {
        assertEquals("Waiting for Wi-Fi", TvConnectionState().message)
        assertTrue(TvConnectionState(savedName = "Living room").message.contains("waiting for Wi-Fi"))
        assertTrue(TvConnectionState(wifi = true, searching = true, savedName = "Living room").message.startsWith("Reconnecting"))
        assertTrue(TvConnectionState(wifi = true, savedName = "Living room").message.contains("unavailable"))
        assertTrue(TvConnectionState(wifi = true, savedName = "Living room", renderer = tv()).message.startsWith("Connected"))
    }
}
