package com.movieworld.android

import com.movieworld.android.ui.detail.CastReceiver
import com.movieworld.android.ui.detail.distinctCastReceivers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastDiscoveryTest {
    @Test fun selectedReceiverCanReturnUnderANewRouteId() {
        val selected = CastRouteIdentity("original-route", "jvc-4k")
        val other = CastRouteIdentity("other-route", "jvc-2k")
        val rediscovered = CastRouteIdentity("new-route", "jvc-4k")
        assertNull(selected.resolve(listOf(other)))
        assertEquals("new-route", selected.resolve(listOf(other, rediscovered)))
        assertEquals("original-route", selected.resolve(listOf(rediscovered, selected)))
    }

    @Test fun aRouteReassignedToAnotherReceiverIsRejected() {
        val selected = CastRouteIdentity("original-route", "jvc-4k")
        assertNull(selected.resolve(listOf(CastRouteIdentity("original-route", "jvc-2k"))))
    }

    @Test fun aReceiverWithoutCastMetadataCanStillUseItsOriginalRoute() {
        val selected = CastRouteIdentity("original-route")
        assertEquals("original-route", selected.resolve(listOf(selected)))
        assertNull(selected.resolve(listOf(CastRouteIdentity("different-route"))))
    }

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
