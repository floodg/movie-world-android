package com.movieworld.android

import com.movieworld.android.ui.detail.CastReceiver
import com.movieworld.android.ui.detail.distinctCastReceivers
import org.junit.Assert.assertEquals
import org.junit.Test

class CastDiscoveryTest {
    @Test fun collapsesDuplicateRoutesWithoutCombiningSameNamedTvs() {
        val name = "JVC 2K Android TV"
        val first = CastReceiver("route-1", name, "cast-1", "192.168.1.10:8009")
        val second = CastReceiver("route-2", name, "cast-2", "192.168.1.11:8009")
        val unknown = CastReceiver("legacy", "Legacy TV")
        val discovered = listOf(
            first, second, unknown,
            first.copy(id = "duplicate-id", endpoint = null),
            second.copy(id = "duplicate-endpoint", deviceId = null),
        )
        assertEquals(listOf(first, second, unknown), distinctCastReceivers(discovered))
    }
}
