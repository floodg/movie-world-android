package com.movieworld.android

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackStartupDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun versionThreeUpgradesBeforeFavouritesLoad() = verifyStartup(3)

    @Test fun previouslyInstalledVersionFourOpensAndKeepsItsData() = verifyStartup(4)

    private fun verifyStartup(version: Int) = runBlocking {
        val name = "playback-startup-${UUID.randomUUID()}"
        val isolatedPreferences = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(oldName: String, mode: Int) =
                baseContext.getSharedPreferences(name, mode)
        }

        try {
            seedDatabase(name, version)
            val db = PlaybackDatabase.open(context, name)
            try {
                val access = db.access()
                val favourites = Favourites(isolatedPreferences, access)
                assertEquals(setOf("1305"), withTimeout(10_000) { favourites.ids.first { it.isNotEmpty() } })
                val progress = access.find("1305")
                assertEquals(300L, progress.position)
                assertEquals(7200L, progress.duration)
                assertEquals("phone", progress.origin)
                assertTrue(progress.dirty)
                assertTrue(access.find("1306").finished)
                assertEquals(12L, access.findFavourite("1306").removed)
                assertEquals("12345", access.syncValue("owner"))
                if (version == 4) {
                    val download = access.download("1305")
                    assertEquals("/movies/1305.mp4", download.path)
                    assertEquals(42L, download.bytes)
                } else {
                    assertNull(access.download("1305"))
                }
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
            context.deleteSharedPreferences(name)
        }
    }

    private fun seedDatabase(name: String, version: Int) {
        context.openOrCreateDatabase(name, 0, null).use { old ->
            old.execSQL("""CREATE TABLE progress (
                movieId TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, duration INTEGER NOT NULL,
                updated INTEGER NOT NULL, finished INTEGER NOT NULL, dirty INTEGER NOT NULL, origin TEXT NOT NULL)""")
            old.execSQL("""CREATE TABLE favourites (
                movieId TEXT NOT NULL PRIMARY KEY, updated INTEGER NOT NULL, removed INTEGER,
                dirty INTEGER NOT NULL, origin TEXT NOT NULL)""")
            old.execSQL("CREATE TABLE sync_state (`key` TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            old.execSQL("INSERT INTO progress VALUES ('1305',300,7200,10,0,1,'phone')")
            old.execSQL("INSERT INTO progress VALUES ('1306',600,600,12,1,1,'phone')")
            old.execSQL("INSERT INTO favourites VALUES ('1305',10,NULL,1,'phone')")
            old.execSQL("INSERT INTO favourites VALUES ('1306',12,12,1,'phone')")
            old.execSQL("INSERT INTO sync_state VALUES ('owner','12345')")
            if (version == 4) {
                old.execSQL("CREATE TABLE downloads (movieId TEXT NOT NULL PRIMARY KEY, path TEXT NOT NULL, bytes INTEGER NOT NULL)")
                old.execSQL("INSERT INTO downloads VALUES ('1305','/movies/1305.mp4',42)")
            }
            // Identity hashes from the Room-generated implementations in the deployed builds.
            val hash = if (version == 4) "e0587aedabfc1822cb32c78f37bde7ab" else "7a4ea694395bcb8f79b7afbd4d09e138"
            old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            old.execSQL("INSERT INTO room_master_table VALUES (42, ?)", arrayOf(hash))
            old.version = version
        }
    }
}
