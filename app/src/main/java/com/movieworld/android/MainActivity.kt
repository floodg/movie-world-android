package com.movieworld.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.movieworld.android.ui.AppGraph
import com.movieworld.android.ui.MovieWorldApp
import com.movieworld.android.ui.theme.MovieWorldTheme

class MainActivity : ComponentActivity() {
    private val volumeKeys = VolumeKeyRouter({ Playback.state.value }, { VolumeFeedback.foreground }) { session, steps ->
        Playback.adjustVolume(this, session, steps)
    }
    private var volumeToast: Toast? = null
    private var restoreVolumeWindow: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        restoreVolumeWindow = installVolumeWindow(window, ::handleVolumeKey)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                VolumeFeedback.messages.collect { message ->
                    volumeToast?.cancel()
                    volumeToast = Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).also { it.show() }
                }
            }
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val graph = AppGraph(applicationContext, ::openTelegram)
        setContent {
            MovieWorldTheme { MovieWorldApp(graph) }
        }
    }

    override fun onResume() {
        super.onResume()
        VolumeFeedback.foreground = true
        TvConnection.get(applicationContext).recheckNetwork()
        CloudSync.get(applicationContext).reconcileNow()
    }

    override fun onPause() {
        VolumeFeedback.background()
        volumeKeys.clear()
        volumeToast?.cancel()
        super.onPause()
    }

    internal fun handleVolumeKey(event: KeyEvent): Boolean =
        volumeKeys.handle(event.keyCode, event.action, event.repeatCount, event.isCanceled)

    override fun onDestroy() {
        restoreVolumeWindow?.invoke()
        super.onDestroy()
    }

    private fun openTelegram(link: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(Intent(intent).setPackage("org.telegram.messenger"))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "Install Telegram or a web browser to open this post.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
