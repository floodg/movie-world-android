package com.movieworld.android

import android.content.Context
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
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
internal class GoogleCastSession(context: Context, private val sdk: CastContext, private val routeId: String) {
    private val router = MediaRouter.getInstance(context)
    private val manager = sdk.sessionManager
    private var selected = false
    private var contentId: String? = null
    private var device: CastDevice? = null
    var name = "TV"
        private set

    private val client: RemoteMediaClient?
        get() = manager.currentCastSession
            ?.takeIf { session ->
                router.selectedRoute.id == routeId && session.isConnected &&
                    (device?.let { expected -> session.castDevice?.let(expected::isSameDevice) } != false)
            }
            ?.remoteMediaClient

    val connected get() = client != null

    suspend fun connect() {
        val selector = sdk.mergedSelector ?: error("Google Cast discovery is unavailable. Try again.")
        val route = router.routes.firstOrNull {
            it.id == routeId && it.isEnabled && it.matchesSelector(selector)
        } ?: error("The Cast device is no longer available. Open Cast to TV to try again.")
        name = route.name
        device = route.extras?.let(CastDevice::getFromBundle)
        selected = true
        router.selectRoute(route)
        val ready = withTimeoutOrNull(25_000) {
            // Selection is reported to Cast asynchronously by MediaRouter.
            delay(250)
            while (!connected && router.selectedRoute.id == routeId) delay(250)
            connected
        }
        check(ready == true) { "Could not connect to $name. Check that it is on the same Wi-Fi and try again." }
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
                receiver.load(request).setResultCallback { continuation.resume(it.status.isSuccess) }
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

    fun status(): Status? {
        val receiver = client ?: return null
        val status = receiver.mediaStatus ?: return null
        if (status.mediaInfo?.contentId != contentId || contentId == null) return null
        return Status(status.playerState, status.idleReason,
            receiver.approximateStreamPosition / 1000, receiver.streamDuration / 1000)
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
        if (!selected || router.selectedRoute.id != routeId) return
        val remoteContent = client?.mediaInfo?.contentId
        manager.endCurrentSession(remoteContent == null || contentId == remoteContent)
        if (router.selectedRoute.id == routeId) router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
    }
}
