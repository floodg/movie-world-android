package com.movieworld.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.movieworld.android.DownloadStatus
import com.movieworld.android.HomeConnection
import com.movieworld.android.Movie
import com.movieworld.android.MovieDownloads
import com.movieworld.android.Playback
import com.movieworld.android.TelegramSource
import com.movieworld.android.ui.theme.PillShape
import com.movieworld.android.ui.theme.Success
import androidx.compose.ui.platform.LocalContext

val LocalMovieDownloads = staticCompositionLocalOf<MovieDownloads?> { null }

@Composable
fun rememberDownloadStatus(movie: Movie): DownloadStatus {
    val downloads = LocalMovieDownloads.current ?: return DownloadStatus()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val home by HomeConnection.get(context).state.collectAsStateWithLifecycle()
    val telegram by TelegramSource.get(context).state.collectAsStateWithLifecycle()
    val cast by Playback.state.collectAsStateWithLifecycle()
    val status by produceState(DownloadStatus(), downloads, lifecycle, movie.id, home.address, telegram.step,
        cast.active, cast.controllable) {
        value = DownloadStatus()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            downloads.status(movie).collect { value = it }
        }
    }
    // A previous PC result stops being available as soon as the home connection goes away.
    return status.copy(pc = status.pc && home.address != null)
}

@Composable
fun DownloadBadge(status: DownloadStatus, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (!status.downloaded) return
    Row(modifier.background(Color.Black.copy(alpha = 0.8f), PillShape)
        .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 5.dp)
        .clearAndSetSemantics { contentDescription = status.label },
        verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.DownloadDone, null, Modifier.size(18.dp), tint = Success)
        Spacer(Modifier.width(5.dp))
        val label = if (compact) when {
            status.phone && status.pc -> "Phone + PC"
            status.phone -> "Phone"
            else -> "PC"
        } else status.label
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White, maxLines = 1)
    }
}
