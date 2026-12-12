package com.movieworld.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.movieworld.android.ui.components.DownloadBadge
import com.movieworld.android.ui.components.PosterCard
import com.movieworld.android.ui.theme.MovieWorldTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DownloadIndicatorDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun posterAnnouncesDownloadedLocation() {
        compose.setContent { MovieWorldTheme {
            PosterCard(Movie("1", "Sample Movie", "2019", "7.8", null), {},
                downloads = DownloadStatus(phone = true))
        } }
        compose.onNodeWithContentDescription("Sample Movie, 2019, Downloaded · Phone").assertIsDisplayed()
    }

    @Test fun fullBadgeShowsBothLocations() {
        compose.setContent { MovieWorldTheme { DownloadBadge(DownloadStatus(phone = true, pc = true)) } }
        compose.onNodeWithContentDescription("Downloaded · Phone + PC").assertIsDisplayed()
    }

    @Test fun migrationPreservesProgressAndCreatesLocalDownloadIndex() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "download-migration-test.sqlite"
        context.deleteDatabase(name)
        context.openOrCreateDatabase(name, 0, null).use { old ->
            old.execSQL("CREATE TABLE progress (movieId TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL, duration INTEGER NOT NULL, updated INTEGER NOT NULL, finished INTEGER NOT NULL, dirty INTEGER NOT NULL, origin TEXT NOT NULL)")
            old.execSQL("CREATE TABLE favourites (movieId TEXT NOT NULL PRIMARY KEY, updated INTEGER NOT NULL, removed INTEGER, dirty INTEGER NOT NULL, origin TEXT NOT NULL)")
            old.execSQL("CREATE TABLE sync_state (`key` TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            old.execSQL("INSERT INTO progress VALUES ('1', 120, 600, 99, 0, 0, 'phone')")
            old.version = 3
        }
        val db = Room.databaseBuilder(context, PlaybackDatabase::class.java, name)
            .addMigrations(PlaybackDatabase.MIGRATION_3_4).build()
        try {
            assertEquals(120L, db.access().find("1").position)
            db.access().saveDownload(PlaybackDatabase.Download().apply {
                movieId = "1"; path = "/local/movie.mp4"; bytes = 42
            })
            assertEquals(42L, db.access().download("1").bytes)
            db.access().deleteDownload("1")
            assertNull(db.access().download("1"))
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
