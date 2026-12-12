package com.movieworld.android

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class MediaReconnectTest {
    @Test fun tvResetLeavesVideoAndSubtitlesAvailableForRangeReconnect() {
        val movie = File.createTempFile("reconnect-video", ".mp4")
        val captions = File.createTempFile("reconnect-captions", ".srt")
        RandomAccessFile(movie, "rw").use { it.setLength(32L * 1024 * 1024) }
        captions.writeText("1\n00:00:00,000 --> 00:00:02,000\nCaption\n")
        val interrupted = CountDownLatch(1)
        val localAborts = AtomicInteger()
        try {
            MediaServer(InetAddress.getLoopbackAddress(), movie, "video/mp4", captions,
                videoAborted = { localAborts.incrementAndGet() }) {
                if (it.contains("interrupted after")) interrupted.countDown()
            }.use { server ->
                val url = URL(server.url)
                Socket(url.host, url.port).use { client ->
                    client.soTimeout = 3000
                    client.getOutputStream().write("GET ${url.path} HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                    assertTrue(client.getInputStream().read(ByteArray(1024)) > 0)
                    client.setSoLinger(true, 0)
                }
                assertTrue("Video write must observe the TV reset", interrupted.await(5, TimeUnit.SECONDS))
                assertEquals("Peer resets must not trigger automatic restarts", 0, localAborts.get())
                val resumed = URL(server.url).openConnection() as HttpURLConnection
                try {
                    resumed.connectTimeout = 3000
                    resumed.readTimeout = 3000
                    resumed.setRequestProperty("Range", "bytes=1000000-1000031")
                    assertEquals(206, resumed.responseCode)
                    assertArrayEquals(ByteArray(32), resumed.inputStream.readBytes())
                } finally { resumed.disconnect() }
                val subtitles = URL(server.subtitleUrl).openConnection() as HttpURLConnection
                try {
                    subtitles.connectTimeout = 3000
                    subtitles.readTimeout = 3000
                    assertEquals(200, subtitles.responseCode)
                    assertEquals(captions.readText(), subtitles.inputStream.bufferedReader().readText())
                } finally { subtitles.disconnect() }
            }
        } finally { movie.delete(); captions.delete() }
    }
}
