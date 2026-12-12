package com.movieworld.android

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/** Keep ownership through key-up, even if playback ends while a button is held. */
internal class VolumeKeyRouter(
    private val state: () -> CastState,
    private val foreground: () -> Boolean,
    private val adjust: (String, Int) -> Unit,
) {
    private val held = mutableMapOf<Int, String>()
    fun handle(code: Int, action: Int, repeat: Int = 0, cancelled: Boolean = false): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!foreground()) { held.clear(); return false }
        if (action == KeyEvent.ACTION_UP) return held.remove(code) != null
        if (action != KeyEvent.ACTION_DOWN) return false
        val snapshot = state()
        val eligible = snapshot.active && snapshot.controllable &&
            snapshot.destination == PlaybackDestination.TV && snapshot.sessionId.isNotBlank()
        if (repeat == 0 && eligible) held[code] = snapshot.sessionId
        val session = held[code] ?: return false
        if (!cancelled && eligible && session == snapshot.sessionId)
            adjust(session, if (code == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
        return true
    }
    fun clear() = held.clear()
}

private fun Context.mainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext.mainActivity()
    else -> null
}

internal fun installVolumeWindow(window: Window, handle: ((KeyEvent) -> Boolean)?): () -> Unit {
    val original = window.callback
    val oldStream = window.volumeControlStream
    window.volumeControlStream = AudioManager.STREAM_MUSIC
    val callback = if (original != null && handle != null) object : Window.Callback by original {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean =
            handle(event) || original.dispatchKeyEvent(event)
    } else null
    if (callback != null) window.callback = callback
    return {
        if (window.callback === callback && original != null) window.callback = original
        window.volumeControlStream = oldStream
    }
}

/** Dialogs own separate windows, so activity dispatch alone cannot handle their volume keys. */
@Composable
internal fun VolumeKeyWindow(onKey: ((KeyEvent) -> Boolean)? = null) {
    val view = LocalView.current
    DisposableEffect(view, onKey) {
        var parent: Any? = view
        while (parent is View && parent !is DialogWindowProvider) parent = parent.parent
        val window = (parent as? DialogWindowProvider)?.window
        val activity = view.context.mainActivity()
        val handle = onKey ?: activity?.let { { event: KeyEvent -> it.handleVolumeKey(event) } }
        val restore = window?.let { installVolumeWindow(it, handle) }
        onDispose { restore?.invoke() }
    }
}
