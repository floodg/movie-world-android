package com.movieworld.android

/** Keep the sender and its media URL alive while the Cast SDK attempts to reconnect. */
internal class CastRecovery(private val graceMs: Long = 60_000) {
    enum class Result { AVAILABLE, INTERRUPTED, WAITING, RECOVERED, EXPIRED }

    private var interruptedAt: Long? = null
    val waiting: Boolean get() = interruptedAt != null

    fun observe(nowMs: Long, available: Boolean): Result {
        val since = interruptedAt
        if (available) {
            interruptedAt = null
            return if (since == null) Result.AVAILABLE else Result.RECOVERED
        }
        if (since == null) {
            interruptedAt = nowMs
            return Result.INTERRUPTED
        }
        return if (nowMs - since >= graceMs) Result.EXPIRED else Result.WAITING
    }
}
