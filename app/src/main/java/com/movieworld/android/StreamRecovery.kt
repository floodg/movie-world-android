package com.movieworld.android

/** Only a recent, local video socket abort can restart an otherwise playing movie. */
internal class StreamRecovery {
    private var abortedAt: Long? = null
    private var attempts = 0

    @Synchronized fun aborted(now: Long) { abortedAt = now }

    @Synchronized fun takeRetry(now: Long, playing: Boolean, position: Long, duration: Long): Boolean {
        val aborted = abortedAt ?: return false
        // Consume ineligible failures too, so they cannot restart a later stop.
        abortedAt = null
        if (!playing || position <= 0 || (duration > 0 && position >= duration - 30) ||
            now - aborted !in 0..15_000 || attempts >= 2) return false
        attempts++
        return true
    }
}

internal fun isLocalConnectionAbort(error: Throwable): Boolean =
    generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(8).any {
        (it is java.net.SocketException && it.message.orEmpty().contains("Software caused connection abort", true)) ||
            it.message.orEmpty().contains("ECONNABORTED")
    }
