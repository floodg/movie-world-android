package com.movieworld.android

import java.io.IOException
import java.net.SocketException
import org.junit.Assert.*
import org.junit.Test

class StreamRecoveryTest {
    @Test fun screenshotAbortFollowedByStopRecoversSavedPosition() {
        val recovery = StreamRecovery()
        recovery.aborted(38_809)
        // STOPPED at :44.272; the second STOPPED sample at :46.344 used to end the session.
        assertTrue(recovery.takeRetry(46_344, playing = true, position = 6456, duration = 9995))
        assertFalse(recovery.takeRetry(48_344, playing = true, position = 6456, duration = 9995))
    }

    @Test fun ordinaryStopWithoutLocalSocketFailureNeverRestarts() {
        assertFalse(StreamRecovery().takeRetry(100, true, 6456, 9995))
        assertFalse(isLocalConnectionAbort(SocketException("Connection reset")))
        assertFalse(isLocalConnectionAbort(SocketException("Broken pipe")))
        assertFalse(isLocalConnectionAbort(SocketException("Socket closed")))
    }

    @Test fun androidAbortIsRecognizedIncludingWrappedErrno() {
        assertTrue(isLocalConnectionAbort(SocketException("Software caused connection abort")))
        assertTrue(isLocalConnectionAbort(IOException("write failed",
            IOException("write failed: ECONNABORTED (Software caused connection abort)"))))
    }

    @Test fun pauseAndCompletedMovieAreNeverRestartedByAbort() {
        val paused = StreamRecovery().apply { aborted(100) }
        assertFalse(paused.takeRetry(200, false, 6456, 9995))
        assertFalse(paused.takeRetry(300, true, 6456, 9995))
        val ended = StreamRecovery().apply { aborted(100) }
        assertFalse(ended.takeRetry(200, true, 9970, 9995))
    }

    @Test fun oldAbortAndMissingPositionCannotCauseLaterRestart() {
        val old = StreamRecovery().apply { aborted(100) }
        assertFalse(old.takeRetry(15_101, true, 6456, 9995))
        val initial = StreamRecovery().apply { aborted(100) }
        assertFalse(initial.takeRetry(200, true, 0, 9995))
    }

    @Test fun repeatedNetworkFaultsHaveTwoRetriesPerSession() {
        val recovery = StreamRecovery()
        repeat(2) { i ->
            recovery.aborted(i * 60_000L)
            assertTrue(recovery.takeRetry(i * 60_000L + 8000, true, 6456, 9995))
        }
        recovery.aborted(120_000)
        assertFalse(recovery.takeRetry(128_000, true, 6456, 9995))
    }

    @Test fun reopenedVideoUsesExistingBoundedSeekRecovery() {
        val recovery = StreamRecovery().apply { aborted(100) }
        assertTrue(recovery.takeRetry(8100, true, 6456, 9995))
        val resume = ResumeRecovery().apply { resume(8100, 6456) }
        assertFalse(resume.observe("PLAYING", 10100, seeking = true))
        assertTrue(resume.expired(38100))
        assertFalse(resume.observe("PLAYING", 12100, seeking = false))
        assertEquals(ResumeRecovery.Decision.STOP, resume.stopped(14100))
    }
}
