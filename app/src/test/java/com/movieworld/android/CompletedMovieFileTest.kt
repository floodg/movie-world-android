package com.movieworld.android

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CompletedMovieFileTest {
    @Test fun missingEmptyAndTruncatedFilesAreNotDownloaded() {
        val file = File.createTempFile("movie-download", ".mp4")
        try {
            assertFalse(completedMovieFile(file, 4))
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            assertTrue(completedMovieFile(file, 4))
            assertFalse(completedMovieFile(file, 5))
            file.delete()
            assertFalse(completedMovieFile(file, 4))
        } finally { file.delete() }
    }
}
