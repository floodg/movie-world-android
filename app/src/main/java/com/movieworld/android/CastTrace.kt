package com.movieworld.android

import android.content.Context
import android.util.Log
import java.util.concurrent.Executors

private val castTraceWriter = Executors.newSingleThreadExecutor()

internal fun logCast(context: Context, attempt: String, event: String, movieId: String = "") {
    val app = context.applicationContext
    val message = OperationLog.clean("Cast [$attempt] $event").replace('\n', ' ').replace('\r', ' ')
    Log.i("MovieWorldCast", message)
    castTraceWriter.execute { OperationLog.record(app, "cast", message, movieId = movieId) }
}

internal class CastTrace(context: Context, private val attempt: String, private val movieId: String) {
    private val app = context.applicationContext
    @Volatile var loadSent = false
        private set

    fun log(event: String) = logCast(app, attempt, event, movieId)

    fun markLoadSent() {
        loadSent = true
        log("Movie load sent to Cast SDK")
    }
}
