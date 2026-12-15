package com.movieworld.android

import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class PlaybackProtocolTest {
    @Test fun rangeBoundariesAndLargeFiles() {
        assertEquals(0L to 99L, byteRange(null, 100))
        assertEquals(5L to 9L, byteRange("bytes=5-9", 100))
        assertEquals(95L to 99L, byteRange("bytes=95-", 100))
        assertEquals(95L to 99L, byteRange("bytes=-5", 100))
        assertEquals(0L to 99L, byteRange("bytes=-500", 100))
        assertEquals(5L to 99L, byteRange("bytes=5-500", 100))
        assertEquals(4_000_000_000L to 4_999_999_999L, byteRange("bytes=4000000000-", 5_000_000_000))
        listOf("bytes=100-", "bytes=-0", "bytes=-", "bytes=9-5", "bytes=1-2,4-5",
            "bytes=9999999999999999999999-", "garbage").forEach {
            assertNull(it, byteRange(it, 100))
        }
        assertNull(byteRange("bytes=0-", 0))
    }

    @Test fun serverSupportsTvHeadAndSeekingAndRejectsOtherPaths() {
        val movie = File.createTempFile("movie-world-test", ".mp4")
        movie.writeBytes(ByteArray(128) { it.toByte() })
        try {
            MediaServer(InetAddress.getLoopbackAddress(), movie, "video/mp4").use { server ->
                fun request(method: String, range: String? = null, path: String = server.url): HttpURLConnection =
                    (URL(path).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 2_000
                        readTimeout = 2_000
                        requestMethod = method
                        if (range != null) setRequestProperty("Range", range)
                    }
                val head = request("HEAD")
                try {
                    assertEquals(200, head.responseCode)
                    assertEquals("128", head.getHeaderField("Content-Length"))
                    assertEquals(0, head.inputStream.readBytes().size)
                } finally { head.disconnect() }
                val seek = request("GET", "bytes=64-79")
                try {
                    assertEquals(206, seek.responseCode)
                    assertEquals("bytes 64-79/128", seek.getHeaderField("Content-Range"))
                    assertArrayEquals(ByteArray(16) { (it + 64).toByte() }, seek.inputStream.readBytes())
                } finally { seek.disconnect() }
                val invalid = request("GET", "bytes=128-")
                try { assertEquals(416, invalid.responseCode) } finally { invalid.disconnect() }
                val missing = request("GET", path = server.url.substringBefore("/media/") + "/other")
                try { assertEquals(404, missing.responseCode) } finally { missing.disconnect() }
            }
        } finally { movie.delete() }
    }

    @Test fun timeAndXmlHandleActualDlnaResponses() {
        assertEquals(3723L, parseTime("01:02:03.000"))
        assertEquals(-1L, parseTime("NOT_IMPLEMENTED"))
        assertEquals("01:02:03", formatTime(3723))
        val response = xml("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
            <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
            <RelTime>00:02:10</RelTime></u:GetPositionInfoResponse></s:Body></s:Envelope>""")
        assertEquals("00:02:10", response.text("RelTime"))
        try {
            xml("""<!DOCTYPE tv [<!ENTITY leak SYSTEM "file:///private">]><tv>&leak;</tv>""")
            fail("Document types must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun castPreflightAndRangeRequestsRequireTheMovieUrl() {
        val movie = File.createTempFile("movie-world-cast", ".mp4")
        movie.writeBytes(byteArrayOf(1, 2, 3))
        try {
            MediaServer(InetAddress.getLoopbackAddress(), movie, "video/mp4", castCors = true).use { server ->
                fun request(method: String, address: String = server.url, verify: (HttpURLConnection) -> Unit) {
                    val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                        requestMethod = method
                        setRequestProperty("Origin", "https://receiver.example")
                        if (method == "GET") setRequestProperty("Range", "bytes=1-2")
                        if (method == "OPTIONS") {
                            setRequestProperty("Access-Control-Request-Method", "GET")
                            setRequestProperty("Access-Control-Request-Headers", "range")
                            setRequestProperty("Access-Control-Request-Private-Network", "true")
                        }
                        connectTimeout = 2_000
                        readTimeout = 2_000
                    }
                    try { verify(connection) } finally { connection.disconnect() }
                }
                request("OPTIONS") {
                    assertEquals(204, it.responseCode)
                    assertEquals("*", it.getHeaderField("Access-Control-Allow-Origin"))
                    assertEquals("Range", it.getHeaderField("Access-Control-Allow-Headers"))
                    assertEquals("true", it.getHeaderField("Access-Control-Allow-Private-Network"))
                }
                request("GET") {
                    assertEquals(206, it.responseCode)
                    assertEquals("*", it.getHeaderField("Access-Control-Allow-Origin"))
                    assertEquals("bytes 1-2/3", it.getHeaderField("Content-Range"))
                    assertArrayEquals(byteArrayOf(2, 3), it.inputStream.readBytes())
                }
                request("OPTIONS", "${server.url}/missing") {
                    assertEquals(404, it.responseCode)
                    assertNull(it.getHeaderField("Access-Control-Allow-Origin"))
                }
            }
        } finally { movie.delete() }
    }
}
