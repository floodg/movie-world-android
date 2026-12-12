package com.movieworld.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class VolumeState(
    val supported: Boolean? = null,
    val level: Int? = null,
    val error: String? = null,
)

internal data class VolumeRange(val minimum: Int, val maximum: Int, val step: Int) {
    init { require(minimum >= 0 && maximum >= minimum && maximum <= 65535 && step > 0) }
    fun adjust(current: Int, steps: Int): Int =
        (current.toLong() + steps.toLong() * step).coerceIn(minimum.toLong(), maximum.toLong()).toInt()
}

internal interface VolumeControl {
    val range: VolumeRange
    suspend fun read(): Int
    suspend fun write(value: Int)
}

/** Independent of transport polling and its progress/warning snapshots. */
internal object VolumeFeedback {
    val mutableState = MutableStateFlow(VolumeState())
    val state = mutableState.asStateFlow()
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val epoch = AtomicLong()
    @Volatile var foreground = false
    fun background() { foreground = false; epoch.incrementAndGet() }
}

/** A single bounded queue per session; a background/foreground transition invalidates old work. */
internal class TvVolumeController(
    scope: CoroutineScope,
    private val current: (Long) -> Boolean,
    private val resolve: suspend () -> VolumeControl?,
    private val publish: (VolumeState) -> Unit,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var pending = 0
    private var epoch = -1L
    private var control: VolumeControl? = null
    private var resolved = false
    private val worker = scope.launch {
        for (ignored in wake) {
            delay(80) // Fold hardware autorepeat into one relative change.
            val batch = synchronized(this@TvVolumeController) {
                (pending to epoch).also { pending = 0 }
            }
            val (steps, generation) = batch
            if (steps == 0 || !current(generation)) continue
            try {
                if (!resolved) { control = resolve(); resolved = true }
                val target = control
                if (target == null) {
                    if (current(generation)) publish(VolumeState(supported = false,
                        error = "This TV does not support volume control from Movie World."))
                    continue
                }
                if (!current(generation)) continue
                val before = target.read()
                check(before in target.range.minimum..target.range.maximum) { "The TV returned an invalid volume." }
                val desired = target.range.adjust(before, steps)
                if (!current(generation)) continue
                if (desired != before) target.write(desired)
                if (!current(generation)) continue
                val confirmed = target.read()
                check(confirmed in target.range.minimum..target.range.maximum) { "The TV returned an invalid volume." }
                if (current(generation)) publish(VolumeState(supported = true, level = confirmed))
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                // A timeout may have applied the write: never retry it using a cached level.
                if (current(generation)) publish(VolumeState(supported = control?.let { true },
                    error = "Could not change TV volume. Check the TV and Wi-Fi, then try again."))
            }
        }
    }

    @Synchronized fun adjust(steps: Int, generation: Long) {
        if (!current(generation)) return
        if (epoch != generation) { pending = 0; epoch = generation }
        pending = (pending + steps.coerceIn(-1, 1)).coerceIn(-1000, 1000)
        wake.trySend(Unit)
    }

    fun close() { wake.close(); worker.cancel() }
}
