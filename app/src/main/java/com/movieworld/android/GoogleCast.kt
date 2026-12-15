package com.movieworld.android

import android.content.Context
import androidx.mediarouter.media.MediaRouter
import androidx.mediarouter.media.MediaRouteSelector
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MovieCastOptions : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

private val castInitializer = Executors.newSingleThreadExecutor()

internal suspend fun castContext(context: Context): CastContext = withContext(Dispatchers.Main.immediate) {
    suspendCancellableCoroutine { continuation ->
        CastContext.getSharedInstance(context.applicationContext, castInitializer)
            .addOnSuccessListener { continuation.resume(it) }
            .addOnFailureListener {
                continuation.resumeWithException(IllegalStateException(
                    "Google Cast is unavailable. Check that Google Play services is up to date.", it))
            }
            .addOnCanceledListener { continuation.cancel() }
    }
}

internal const val CAST_MEDIA_ERROR =
    "The receiver could not play this movie. Check the Wi-Fi connection or try an H.264/AAC MP4."

/** Cast SDK objects and route selection stay on the Android main thread. */
internal class GoogleCastSession(context: Context, private val sdk: CastContext, private val requestedRoute: CastRouteIdentity,
    private val trace: CastTrace) {
    private val router = MediaRouter.getInstance(context)
    private val manager = sdk.sessionManager
    private var selectedRouteId: String? = null
    private var contentId: String? = null
    private var device: CastDevice? = null
    private var listening = false
    private var startError: Int? = null
    private var playbackSession: CastSession? = null
    private var sessionEnded = false
    var name = "TV"
        private set

    private fun matchesDevice(session: CastSession): Boolean? =
        device?.let { expected -> session.castDevice?.let(expected::isSameDevice) }

    private fun routeSelected() = router.selectedRoute.id == selectedRouteId

    private val sessionListener = object : SessionManagerListener<CastSession> {
        private fun report(event: String, session: CastSession, status: Int? = null) {
            val code = status?.let { " status=$it reason=${sdk.getCastReasonCodeForCastStatusCode(it)}" }.orEmpty()
            trace.log("$event$code selectedRoute=${routeSelected()} deviceMatches=${matchesDevice(session)}")
        }

        override fun onSessionStarting(session: CastSession) = report("onSessionStarting", session)
        override fun onSessionStarted(session: CastSession, sessionId: String) = report("onSessionStarted", session)
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            if (matchesDevice(session) != false) startError = error
            report("onSessionStartFailed", session, error)
        }
        override fun onSessionEnding(session: CastSession) = report("onSessionEnding", session)
        override fun onSessionEnded(session: CastSession, error: Int) {
            if (session === playbackSession) sessionEnded = true
            report("onSessionEnded", session, error)
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) = report("onSessionResuming", session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            if (session === playbackSession ||
                (routeSelected() && manager.currentCastSession === session && matchesDevice(session) == true)) {
                playbackSession = session
                sessionEnded = false
                session.remoteMediaClient?.requestStatus()
            }
            report("onSessionResumed", session)
        }
        override fun onSessionResumeFailed(session: CastSession, error: Int) = report("onSessionResumeFailed", session, error)
        override fun onSessionSuspended(session: CastSession, reason: Int) =
            report("onSessionSuspended reason=$reason", session)
    }

    private val client: RemoteMediaClient?
        get() = manager.currentCastSession
            ?.takeIf { session ->
                routeSelected() && session.isConnected && matchesDevice(session) != false
            }
            ?.remoteMediaClient

    val connected get() = client != null

    suspend fun connect() {
        val selector = sdk.mergedSelector ?: error("Google Cast discovery is unavailable. Try again.")
        // The picker stops discovery when its dialog closes. Keep the scan owned here
        // until MediaRouter and the Cast SDK finish establishing the selected session.
        val discovery = object : MediaRouter.Callback() {}
        router.addCallback(selector, discovery, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        try {
            connect(selector)
        } finally {
            router.removeCallback(discovery)
        }
    }

    private suspend fun connect(selector: MediaRouteSelector) {
        val routes = router.routes
        val original = routes.firstOrNull { it.id == requestedRoute.routeId }
        trace.log("Service route lookup present=${original != null} enabled=${original?.isEnabled} " +
            "matchesSelector=${original?.matchesSelector(selector)} routes=${routes.size}")
        val route = withTimeoutOrNull(10_000) {
            resolveRoute(selector) ?: run {
                trace.log("Searching for the selected Cast device")
                var found: MediaRouter.RouteInfo?
                do {
                    delay(250)
                    found = resolveRoute(selector)
                } while (found == null)
                found
            }
        }
        checkNotNull(route) {
            trace.log("Selected Cast device was not rediscovered before timeout")
            "The Cast device is no longer available. Open Cast to TV to try again."
        }
        val routeId = route.id
        trace.log("Service resolved Cast device originalRoute=${routeId == requestedRoute.routeId}")
        name = route.name
        device = route.extras?.let(CastDevice::getFromBundle)
        manager.addSessionManagerListener(sessionListener, CastSession::class.java)
        listening = true
        selectedRouteId = routeId
        trace.log("Calling MediaRouter.selectRoute")
        router.selectRoute(route)
        trace.log("MediaRouter.selectRoute returned selectedRoute=${routeSelected()}")
        val ready = withTimeoutOrNull(25_000) {
            // Selection is reported to Cast asynchronously by MediaRouter.
            delay(250)
            while (!connected && startError == null) delay(250)
            connected
        }
        trace.log("Cast connection connected=${ready == true} startError=$startError timedOut=${ready == null} " +
            "selectedRoute=${routeSelected()} present=${router.routes.any { it.id == routeId }}")
        check(ready == true) {
            val code = startError?.let { " (Cast error $it)" }.orEmpty()
            "Could not connect to $name$code. Check that it is on the same Wi-Fi and try again."
        }
        playbackSession = manager.currentCastSession
    }

    private fun resolveRoute(selector: MediaRouteSelector): MediaRouter.RouteInfo? {
        val eligible = router.routes.filter { it.isEnabled && it.matchesSelector(selector) }
        val identities = eligible.map { route ->
            CastRouteIdentity(route.id, route.extras?.let(CastDevice::getFromBundle)?.deviceId?.takeIf { it.isNotBlank() })
        }
        val routeId = requestedRoute.resolve(identities) ?: return null
        return eligible.firstOrNull { it.id == routeId }
    }

    suspend fun load(url: String, mime: String, title: String, startSeconds: Long) {
        val receiver = client ?: error("Cast connection to $name was lost. Try again.")
        contentId = url
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, title)
        }
        val media = MediaInfo.Builder(url).setContentType(mime)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED).setMetadata(metadata).build()
        val request = MediaLoadRequestData.Builder().setMediaInfo(media)
            .setAutoplay(true).setCurrentTime(startSeconds * 1000).build()
        check(withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine { continuation ->
                val pending = receiver.load(request)
                trace.markLoadSent()
                pending.setResultCallback {
                    trace.log("Movie load result status=${it.status.statusCode} success=${it.status.isSuccess}")
                    continuation.resume(it.status.isSuccess)
                }
            }
        } == true) { CAST_MEDIA_ERROR }
    }

    data class Status(val player: Int, val idleReason: Int, val position: Long, val duration: Long) {
        val playing get() = player == MediaStatus.PLAYER_STATE_PLAYING
        val confirmed get() = playing || player == MediaStatus.PLAYER_STATE_PAUSED
        val idle get() = player == MediaStatus.PLAYER_STATE_IDLE
        val finished get() = idle && idleReason == MediaStatus.IDLE_REASON_FINISHED
        val failed get() = idle && idleReason == MediaStatus.IDLE_REASON_ERROR
    }

    fun status(): Status? = status(client)

    private fun status(receiver: RemoteMediaClient?): Status? {
        val status = receiver?.mediaStatus ?: return null
        if (status.mediaInfo?.contentId != contentId || contentId == null) return null
        return Status(status.playerState, status.idleReason,
            receiver.approximateStreamPosition / 1000, receiver.streamDuration / 1000)
    }

    data class Observation(val connected: Boolean, val ended: Boolean, val replaced: Boolean, val status: Status?)

    fun observe(): Observation {
        val receiver = client
        val currentContent = receiver?.mediaInfo?.contentId
        return Observation(receiver != null, sessionEnded, currentContent != null && currentContent != contentId, status(receiver))
    }

    suspend fun control(command: String, seconds: Long) {
        val receiver = client?.takeIf { status()?.confirmed == true }
            ?: error("Cast playback is temporarily unavailable.")
        val result = when (command) {
            "pause" -> receiver.pause()
            "resume" -> receiver.play()
            "seek" -> receiver.seek(MediaSeekOptions.Builder().setPosition(seconds * 1000).build())
            else -> error("Unknown Cast playback control.")
        }
        check(withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { continuation ->
                result.setResultCallback { continuation.resume(it.status.isSuccess) }
            }
        } == true) { "The Cast device could not ${if (command == "seek") "seek" else command}. Try again." }
    }

    fun close() {
        try {
            if (!routeSelected()) return
            val remoteContent = client?.mediaInfo?.contentId
            manager.endCurrentSession(remoteContent == null || contentId == remoteContent)
            if (routeSelected()) router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
        } finally {
            if (listening) manager.removeSessionManagerListener(sessionListener, CastSession::class.java)
        }
    }
}
