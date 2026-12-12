package com.movieworld.android

import android.content.Context
import android.net.wifi.WifiManager
import java.io.Closeable

/** Scope the radio lock to phone-hosted video, including a locked phone or paused TV. */
@Suppress("DEPRECATION")
internal class StreamingWifiLock(context: Context) : Closeable {
    // Android 13 and earlier also prevent Wi-Fi power saving with the screen off.
    // Android 14+ maps HIGH_PERF to LOW_LATENCY with its foreground restrictions.
    private val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MovieWorld:VideoStream")
        .apply { setReferenceCounted(false); acquire() }

    val isHeld get() = lock.isHeld

    @Synchronized override fun close() { if (lock.isHeld) lock.release() }
}
