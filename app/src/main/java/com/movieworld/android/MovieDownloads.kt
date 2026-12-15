package com.movieworld.android

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class DownloadStatus(val phone: Boolean = false, val pc: Boolean = false) {
    val downloaded get() = phone || pc
    val label get() = when {
        phone && pc -> "Downloaded · Phone + PC"
        phone -> "Downloaded · Phone"
        pc -> "Downloaded · PC"
        else -> ""
    }
}

/** Read-only availability checks. Never prepares, protects or downloads a Telegram file. */
class MovieDownloads(context: Context) {
    private val app = context.applicationContext
    private val access by lazy { PlaybackDatabase.get(app).access() }
    private val phoneChecks = Semaphore(2)
    private val pcChecks = Semaphore(4)
    private val checkedPhone = ConcurrentHashMap<String, Long>()
    private data class PcResult(val checked: Long, val cached: Boolean)
    private val checkedPc = ConcurrentHashMap<Pair<String, String>, PcResult>()

    // Independent streams let a PC hit appear while legacy phone lookup is still pending.
    fun status(movie: Movie): Flow<DownloadStatus> = combine(
        poll { onPhone(movie) }, poll { onPc(movie.id) }, ::DownloadStatus,
    )

    private fun poll(check: suspend () -> Boolean): Flow<Boolean> = flow {
        emit(false)
        while (currentCoroutineContext().isActive) {
            val available = try { withContext(Dispatchers.IO) { check() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            emit(available)
            delay(15_000)
        }
    }

    private suspend fun onPhone(movie: Movie): Boolean {
        access.download(movie.id)?.let { row ->
            if (completedMovieFile(File(row.path), row.bytes)) return true
            access.deleteDownload(movie.id)
        }
        val selected = app.getSharedPreferences("movie-local-videos", Context.MODE_PRIVATE).getString(movie.id, null)
        if (selected != null) {
            try {
                val uri = Uri.parse(selected)
                if (uri.scheme == "content" && app.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                    it.length != 0L
                } == true) return true
            } catch (_: java.io.FileNotFoundException) { }
            catch (_: SecurityException) { }
        }
        // Older app versions did not index completed files. Discover them lazily for visible movies.
        val source = TelegramSource.get(app)
        if (source.state.value.step != "ready" ||
            app.getSharedPreferences("movie-retention", Context.MODE_PRIVATE).all.isEmpty()) return false
        return phoneChecks.withPermit {
            val now = SystemClock.elapsedRealtime()
            if (now - (checkedPhone[movie.id] ?: -60_000L) < 60_000) return@withPermit false
            checkedPhone[movie.id] = now
            try {
                withTimeoutOrNull(5000) {
                    val link = Catalogue(app).details(movie.id)?.telegram ?: return@withTimeoutOrNull false
                    val media = source.resolve(link, movie.title)
                    val file = media.file
                    if (!file.local.isDownloadingCompleted || !completedMovieFile(File(file.local.path), file.size)) {
                        return@withTimeoutOrNull false
                    }
                    remember(app, movie.id, File(file.local.path))
                    true
                } ?: false
            } catch (cancelled: CancellationException) {
                checkedPhone.remove(movie.id)
                throw cancelled
            } catch (_: Exception) { false }
        }
    }

    private suspend fun onPc(id: String): Boolean {
        val home = HomeConnection.get(app)
        val address = home.state.value.address ?: return false
        val key = address to id
        return pcChecks.withPermit {
            val now = SystemClock.elapsedRealtime()
            checkedPc[key]?.takeIf { now - it.checked < 15_000 }?.let { return@withPermit it.cached }
            val cached = try {
                home.client().hasMovie(id) && home.state.value.address == address
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            checkedPc[key] = PcResult(now, cached)
            cached
        }
    }

    companion object {
        /** Called on IO only after a complete video has been obtained by playback. */
        fun remember(context: Context, id: String, file: File) {
            if (!completedMovieFile(file, file.length())) return
            PlaybackDatabase.get(context).access().saveDownload(PlaybackDatabase.Download().apply {
                movieId = id; path = file.absolutePath; bytes = file.length()
            })
        }
    }
}

internal fun completedMovieFile(file: File, expectedBytes: Long): Boolean =
    file.isFile && file.length() > 0 && expectedBytes > 0 && file.length() == expectedBytes
