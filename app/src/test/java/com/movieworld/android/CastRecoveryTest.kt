package com.movieworld.android

import com.movieworld.android.CastRecovery.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastRecoveryTest {
    @Test fun suspensionCanRecoverAfterThePreviousTenSecondLimit() {
        val recovery = CastRecovery()
        assertEquals(Result.AVAILABLE, recovery.observe(0, available = true))
        assertEquals(Result.INTERRUPTED, recovery.observe(1_000, available = false))
        assertEquals(Result.WAITING, recovery.observe(15_000, available = false))
        assertTrue(recovery.waiting)
        assertEquals(Result.RECOVERED, recovery.observe(21_000, available = true))
        assertFalse(recovery.waiting)
    }

    @Test fun persistentLossExpiresAndASecondInterruptionGetsItsOwnWindow() {
        val recovery = CastRecovery()
        assertEquals(Result.INTERRUPTED, recovery.observe(1_000, available = false))
        assertEquals(Result.RECOVERED, recovery.observe(50_000, available = true))
        assertEquals(Result.INTERRUPTED, recovery.observe(51_000, available = false))
        assertEquals(Result.WAITING, recovery.observe(61_000, available = false))
        assertEquals(Result.WAITING, recovery.observe(110_999, available = false))
        assertEquals(Result.EXPIRED, recovery.observe(111_000, available = false))
    }
}
