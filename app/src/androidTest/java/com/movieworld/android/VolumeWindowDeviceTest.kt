package com.movieworld.android

import android.media.AudioManager
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.movieworld.android.ui.theme.MovieWorldTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VolumeWindowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun window(view: View): Window {
        var parent: Any? = view
        while (parent is View && parent !is DialogWindowProvider) parent = parent.parent
        return (parent as DialogWindowProvider).window
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun checkWindow(sheet: Boolean) {
        var visible by mutableStateOf(true)
        var snapshot = CastState(active = true, controllable = true, sessionId = "dialog-test")
        var changes = 0
        val keys = VolumeKeyRouter({ snapshot }, { true }) { _, step -> changes += step }
        var dialogWindow: Window? = null
        var originalCallback: Window.Callback? = null
        var originalStream = 0
        val handle: (KeyEvent) -> Boolean = { keys.handle(it.keyCode, it.action, it.repeatCount, it.isCanceled) }
        compose.setContent {
            MovieWorldTheme {
                if (visible) {
                    val content: @Composable () -> Unit = {
                        val view = LocalView.current
                        DisposableEffect(view) {
                            dialogWindow = window(view)
                            originalCallback = dialogWindow!!.callback
                            originalStream = dialogWindow!!.volumeControlStream
                            onDispose { }
                        }
                        VolumeKeyWindow(handle)
                        Text("Volume test")
                    }
                    if (sheet) ModalBottomSheet(onDismissRequest = { visible = false }) { content() }
                    else Dialog(onDismissRequest = { visible = false }, content = content)
                }
            }
        }
        compose.runOnIdle {
            val window = dialogWindow!!
            assertEquals(AudioManager.STREAM_MUSIC, window.volumeControlStream)
            val callback = window.callback!!
            assertNotSame(originalCallback, callback)
            assertTrue(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
            assertTrue(callback.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1)))
            snapshot = snapshot.copy(active = false)
            assertTrue(callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
            assertEquals(2, changes)
            visible = false
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertSame(originalCallback, dialogWindow!!.callback)
            assertEquals(originalStream, dialogWindow!!.volumeControlStream)
        }
    }

    @Test fun dialogRoutesHeldKeysAndRestoresWindowOnDismiss() = checkWindow(sheet = false)
    @Test fun expandedSheetRoutesHeldKeysAndRestoresWindowOnDismiss() = checkWindow(sheet = true)
}
