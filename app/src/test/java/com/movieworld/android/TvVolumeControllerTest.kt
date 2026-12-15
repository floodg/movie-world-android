package com.movieworld.android

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class TvVolumeControllerTest {
    private class FakeVolume : VolumeControl {
        override val range = VolumeRange(0, 100, 1)
        var value = 20
        val writes = mutableListOf<Int>()
        var failWrite = false
        var beforeRead: suspend () -> Unit = {}
        override suspend fun read(): Int { beforeRead(); return value }
        override suspend fun write(value: Int) {
            if (failWrite) throw java.io.IOException("offline")
            writes += value
            this.value = value
        }
    }

    @Test fun combinesRepeatsReadsExternalChangesAndClamps() = runBlocking {
        val target = FakeVolume()
        val events = Channel<VolumeState>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = TvVolumeController(scope, { true }, { target }) { events.trySend(it) }
        try {
            repeat(5) { controller.adjust(1, 0) }
            assertEquals(25, withTimeout(3000) { events.receive() }.level)
            target.value = 99 // Another remote changed TV volume.
            repeat(5) { controller.adjust(1, 0) }
            assertEquals(100, withTimeout(3000) { events.receive() }.level)
            assertEquals(listOf(25, 100), target.writes)
        } finally { controller.close(); scope.cancel() }
    }

    @Test fun backgroundOrSessionEndDuringReadPreventsWriteAndFeedback() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val target = FakeVolume().apply { beforeRead = { entered.complete(Unit); release.await() } }
        var current = true
        val events = Channel<VolumeState>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = TvVolumeController(scope, { current }, { target }) { events.trySend(it) }
        try {
            controller.adjust(1, 0)
            withTimeout(3000) { entered.await() }
            current = false
            release.complete(Unit)
            delay(150)
            assertTrue(target.writes.isEmpty())
            assertTrue(events.tryReceive().isFailure)
        } finally { controller.close(); scope.cancel() }
    }

    @Test fun foregroundEpochDiscardsOldRepeatsButAcceptsNewPresses() = runBlocking {
        val target = FakeVolume()
        var epoch = 0L
        val events = Channel<VolumeState>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = TvVolumeController(scope, { it == epoch }, { target }) { events.trySend(it) }
        try {
            repeat(10) { controller.adjust(1, 0) }
            epoch = 1
            controller.adjust(-1, 1)
            assertEquals(19, withTimeout(3000) { events.receive() }.level)
            assertEquals(listOf(19), target.writes)
        } finally { controller.close(); scope.cancel() }
    }

    @Test fun unsupportedAndNetworkFailuresReportWithoutKillingWorker() = runBlocking {
        val events = Channel<VolumeState>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val unsupported = TvVolumeController(scope, { true }, { null }) { events.trySend(it) }
        val target = FakeVolume().apply { failWrite = true }
        val controller = TvVolumeController(scope, { true }, { target }) { events.trySend(it) }
        try {
            unsupported.adjust(1, 0)
            assertEquals(false, withTimeout(3000) { events.receive() }.supported)
            controller.adjust(1, 0)
            assertNotNull(withTimeout(3000) { events.receive() }.error)
            target.failWrite = false
            target.value = 40
            controller.adjust(1, 0)
            assertEquals(41, withTimeout(3000) { events.receive() }.level)
        } finally { unsupported.close(); controller.close(); scope.cancel() }
    }
}
