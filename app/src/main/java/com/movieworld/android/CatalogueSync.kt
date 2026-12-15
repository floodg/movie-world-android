package com.movieworld.android

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class CatalogueCursor(val source: String = "", val revision: Long = 0)

internal class CataloguePage(json: JSONObject, cursor: CatalogueCursor) {
    val source: String = json.getString("source")
    val movies: JSONArray = json.getJSONArray("movies")
    val more: Boolean = json.getBoolean("more")
    val after = json.getLong("after")
    val through = json.getLong("through")
    val last = if (movies.length() == 0) after else movies.getJSONObject(movies.length() - 1).getLong("revision")

    init {
        require(json.getInt("version") == 1 && source.matches(Regex("[a-f0-9]{32}")))
        require(after == if (source == cursor.source) cursor.revision else 0L)
        require(movies.length() <= 25 && (!more || movies.length() > 0))
        require(last in after..through && more == (last < through))
        require(movies.length() == 0 || last > after)
    }
}

internal object CatalogueSync {
    private val mutex = Mutex()

    suspend fun refresh(home: HomeConnection, catalogue: Catalogue, address: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val client = home.catalogueClient(address)
                val cursor = catalogue.cursor()
                val response = client.catalogueChanges(cursor, wait = true)
                // Older servers have a draft feed without a publication boundary.
                if (!response.has("through")) return@withLock false
                val first = CataloguePage(response, cursor)
                val release = CatalogueCursor(first.source, first.through)
                if (cursor == release) return@withLock true
                val staged = catalogue.stageFile()
                try {
                    staged.bufferedWriter().use { output ->
                        var page = first
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            check(home.state.value.catalogueAddress == address)
                            for (index in 0 until page.movies.length()) {
                                output.appendLine(page.movies.getJSONObject(index).toString())
                            }
                            if (!page.more) break
                            val next = CatalogueCursor(page.source, page.last)
                            page = CataloguePage(client.catalogueChanges(next, through = first.through), next)
                            require(page.source == first.source && page.through == first.through)
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    check(home.state.value.catalogueAddress == address)
                    catalogue.apply(cursor, release, staged)
                } finally {
                    staged.delete()
                }
                true
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("CatalogueSync", "Catalogue update failed; will retry", failure)
                false
            }
        }
    }
}

internal fun SQLiteDatabase.hasCatalogueAdditions(): Boolean = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'catalogue_additions'", null,
).use { it.moveToFirst() }

internal fun readCatalogueCursor(db: SQLiteDatabase): CatalogueCursor = db.rawQuery(
    "SELECT source, revision FROM catalogue_cursor WHERE singleton = 1", null,
).use { if (it.moveToFirst()) CatalogueCursor(it.getString(0), it.getLong(1)) else CatalogueCursor() }

internal fun applyCatalogueRelease(db: SQLiteDatabase, cursor: CatalogueCursor, release: CatalogueCursor, staged: File) {
    db.beginTransaction()
    try {
        db.execSQL("""CREATE TABLE IF NOT EXISTS catalogue_additions (
            movie_id INTEGER PRIMARY KEY, added_at INTEGER NOT NULL, revision INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS catalogue_cursor (
            singleton INTEGER PRIMARY KEY CHECK (singleton = 1), source TEXT NOT NULL, revision INTEGER NOT NULL
        )""")
        check(readCatalogueCursor(db) == cursor)
        var revision = if (cursor.source == release.source) cursor.revision else 0L
        staged.useLines { lines ->
            lines.forEach { line ->
                val movie = JSONObject(line)
                val next = movie.getLong("revision")
                require(next > revision && next <= release.revision)
                require(movie.optString("poster_url").startsWith("https://image.tmdb.org/"))
                saveMovie(db, movie)
                revision = next
            }
        }
        require(revision == release.revision)
        db.execSQL("INSERT OR REPLACE INTO catalogue_cursor VALUES (1, ?, ?)", arrayOf<Any>(release.source, revision))
        db.setTransactionSuccessful()
    } finally {
        db.endTransaction()
    }
}

private fun saveMovie(db: SQLiteDatabase, movie: JSONObject) {
    val id = movie.getLong("id")
    val title = movie.getString("title")
    val link = movie.getString("telegram_url")
    val addedAt = movie.getLong("added_at")
    require(id in 1_000_000_000L..1_999_999_999L && title.isNotBlank() && addedAt > 0)
    require(link.matches(Regex("https://t\\.me/c/[0-9]{1,20}/[0-9]{1,12}")))
    val present = db.rawQuery("SELECT id FROM movies WHERE telegram_url = ?", arrayOf(link))
        .use { if (it.moveToFirst()) it.getLong(0) else null }
    // Keep a pre-existing phone entry and all personal data referencing its original ID.
    if (present != null && present != id) return
    if (present == null) {
        val collision = db.rawQuery("SELECT 1 FROM movies WHERE id = ?", arrayOf(id.toString()))
            .use { it.moveToFirst() }
        check(!collision) { "Catalogue movie ID is already in use." }
    }
    val values = ContentValues().apply {
        put("id", id)
        put("title", title)
        put("source_title", title)
        put("telegram_url", link)
        put("source_page", 0)
        for (column in listOf("release_year", "tmdb_id", "runtime_minutes")) {
            if (movie.isNull(column)) putNull(column) else put(column, movie.getLong(column))
        }
        for (column in listOf("imdb_id", "poster_url", "backdrop_url", "overview")) {
            if (movie.isNull(column)) putNull(column) else put(column, movie.getString(column))
        }
    }
    if (present == null) db.insertOrThrow("movies", null, values)
    else db.update("movies", values, "id = ?", arrayOf(id.toString()))
    db.execSQL("INSERT OR REPLACE INTO catalogue_additions VALUES (?, ?, ?)",
        arrayOf(id, addedAt, movie.getLong("revision")))
    saveMovieRelations(db, id, movie.getJSONArray("genres"), movie.getJSONArray("cast"))
}

private fun saveMovieRelations(db: SQLiteDatabase, id: Long, genres: JSONArray, cast: JSONArray) {
    db.execSQL("DELETE FROM movie_genres WHERE movie_id = ?", arrayOf(id))
    for (index in 0 until genres.length()) {
        val genre = genres.getString(index)
        db.execSQL("INSERT OR IGNORE INTO genres (name) VALUES (?)", arrayOf(genre))
        db.execSQL("INSERT INTO movie_genres SELECT ?, id FROM genres WHERE name = ?", arrayOf(id, genre))
    }
    db.execSQL("DELETE FROM movie_actors WHERE movie_id = ?", arrayOf(id))
    for (index in 0 until cast.length()) {
        val actor = cast.getJSONObject(index)
        val personId = actor.getLong("tmdb_person_id")
        val character = if (actor.isNull("character")) null else actor.getString("character")
        db.execSQL("INSERT OR IGNORE INTO actors (tmdb_person_id, name) VALUES (?, ?)",
            arrayOf(personId, actor.getString("name")))
        db.execSQL("INSERT INTO movie_actors SELECT ?, id, ?, ? FROM actors WHERE tmdb_person_id = ?",
            arrayOf<Any?>(id, actor.getInt("billing_order"), character, personId))
    }
}
