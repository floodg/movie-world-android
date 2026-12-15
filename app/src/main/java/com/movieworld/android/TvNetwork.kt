package com.movieworld.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.io.ByteArrayInputStream
import java.net.*
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

data class Renderer(val name: String, val id: String, val description: String, val control: String, val service: String,
    val renderingControl: RenderingControl? = null)
data class RenderingControl(val service: String, val control: String, val description: String)
data class TvPosition(val seconds: Long, val duration: Long, val state: String)

internal fun currentWifiNetwork(connectivity: ConnectivityManager): Network? {
    fun isWifi(network: Network) = connectivity.getNetworkCapabilities(network)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    return connectivity.activeNetwork?.takeIf(::isWifi) ?: connectivity.allNetworks.firstOrNull(::isWifi)
}

class TvNetwork(context: Context, selectedNetwork: Network? = null) {
    internal val appContext = context.applicationContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val network: Network = selectedNetwork ?: currentWifiNetwork(connectivity) ?: error("Connect the phone and TV to the same Wi-Fi network.")
    val address: InetAddress = connectivity.getLinkProperties(network)?.linkAddresses
        ?.map { it.address }?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
        ?: error("Wi-Fi does not have a local IPv4 address.")
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

    fun validate(url: String): URL {
        val parsed = URL(url)
        require(parsed.protocol == "http" && parsed.userInfo == null &&
            parsed.ref == null && parsed.host.isNotBlank()) { "Enter a local HTTP TV description URL." }
        val addresses = network.getAllByName(parsed.host)
        require(addresses.isNotEmpty() && addresses.all {
            it is Inet4Address && it.isSiteLocalAddress && !it.isLoopbackAddress && !it.isMulticastAddress
        }) { "The TV address must be on a private local network." }
        return parsed
    }

    fun http(url: String, action: String? = null, body: String? = null, timeout: Int = 6000): String {
        val connection = network.openConnection(validate(url)) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "text/xml; charset=utf-8")
                connection.setRequestProperty("SOAPACTION", action)
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            check(code in 200..299) { "TV returned HTTP $code. Check that it supports DLNA remote playback." }
            return connection.inputStream.use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (output.size() <= 1024 * 1024) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                val bytes = output.toByteArray()
                check(bytes.size <= 1024 * 1024) { "TV response was too large." }
                bytes.toString(Charsets.UTF_8)
            }
        } finally { connection.disconnect() }
    }

    fun renderer(description: String, timeout: Int = 6000): Renderer {
        return parseRenderer(xml(http(description, timeout = timeout)), description) { validate(it) }
    }

    internal fun volumeControl(tv: Renderer): VolumeControl? {
        val service = tv.renderingControl ?: return null
        val range = volumeRange(xml(http(service.description, timeout = 2500))) ?: return null
        fun volumeAction(name: String, args: Map<String, String> = emptyMap()): Element =
            xml(http(service.control, "\"${service.service}#$name\"",
                soapBody(service.service, name, mapOf("Channel" to "Master") + args), timeout = 2500))
        return object : VolumeControl {
            override val range = range
            override suspend fun read(): Int = volumeAction("GetVolume").text("CurrentVolume").toInt()
            override suspend fun write(value: Int) {
                require(value in range.minimum..range.maximum)
                volumeAction("SetVolume", mapOf("DesiredVolume" to value.toString()))
            }
        }
    }

    fun discover(rendererId: String? = null): List<Renderer> {
        val lock = wifi.createMulticastLock("movie-world-discovery").apply { setReferenceCounted(false); acquire() }
        try {
            val locations = linkedSetOf<String>()
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(address, 0))
                network.bindSocket(socket)
                socket.soTimeout = 700
                listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all").forEach { target ->
                    val bytes = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n\r\n").toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("239.255.255.250"), 1900))
                }
                val until = android.os.SystemClock.elapsedRealtime() + 4_000
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    try {
                        val packet = DatagramPacket(ByteArray(16_384), 16_384)
                        socket.receive(packet)
                        val headers = String(packet.data, 0, packet.length).lineSequence()
                            .filter { ':' in it }.associate {
                                it.substringBefore(':').trim().lowercase(java.util.Locale.ROOT) to it.substringAfter(':').trim()
                            }
                        if (rendererId == null || headers["usn"]?.substringBefore("::") == rendererId)
                            headers["location"]?.let { locations += it }
                    } catch (_: SocketTimeoutException) { }
                }
            }
            return locations.take(24).mapNotNull {
                try { renderer(it, timeout = if (rendererId == null) 6000 else 1000)
                    .takeIf { tv -> rendererId == null || tv.id == rendererId } } catch (_: Exception) { null }
            }.distinctBy { it.id }
        } finally { lock.release() }
    }

    fun action(tv: Renderer, name: String, args: Map<String, String> = emptyMap()): Element {
        return xml(http(tv.control, "\"${tv.service}#$name\"",
            soapBody(tv.service, name, args)))
    }

    fun play(tv: Renderer, url: String, title: String, mime: String, subtitleUrl: String? = null) {
        val captions = subtitleUrl?.let {
            "<sec:CaptionInfoEx sec:type=\"srt\">${escapeXml(it)}</sec:CaptionInfoEx>"
        }.orEmpty()
        val metadata = """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:sec="http://www.sec.co.kr/">
            <item id="1" parentID="0" restricted="1"><dc:title>${escapeXml(title)}</dc:title>
            <upnp:class>object.item.videoItem.movie</upnp:class>
            <res protocolInfo="http-get:*:$mime:DLNA.ORG_OP=01;DLNA.ORG_CI=0">${escapeXml(url)}</res>$captions</item></DIDL-Lite>"""
        try { action(tv, "Stop") } catch (_: Exception) { }
        action(tv, "SetAVTransportURI", mapOf("CurrentURI" to url, "CurrentURIMetaData" to metadata))
        action(tv, "Play", mapOf("Speed" to "1"))
    }

    fun position(tv: Renderer): TvPosition {
        val transport = action(tv, "GetTransportInfo").text("CurrentTransportState")
        val position = action(tv, "GetPositionInfo")
        return TvPosition(parseTime(position.text("RelTime")), parseTime(position.text("TrackDuration")), transport)
    }

    fun seek(tv: Renderer, seconds: Long) {
        action(tv, "Seek", mapOf("Unit" to "REL_TIME", "Target" to formatTime(seconds)))
    }

    fun mediaUri(tv: Renderer): String = action(tv, "GetMediaInfo").text("CurrentURI")
}

internal fun soapBody(service: String, name: String, args: Map<String, String>): String {
    val params = (mapOf("InstanceID" to "0") + args).entries.joinToString("") {
        "<${it.key}>${escapeXml(it.value)}</${it.key}>"
    }
    return """<?xml version="1.0" encoding="utf-8"?>
        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
        <s:Body><u:$name xmlns:u="${escapeXml(service)}">$params</u:$name></s:Body></s:Envelope>"""
}

internal fun parseRenderer(document: Element, description: String, validate: (String) -> Unit): Renderer {
    val service = document.getElementsByTagNameNS("*", "service").let { nodes ->
        (0 until nodes.length).map { nodes.item(it) as Element }
            .firstOrNull { it.text("serviceType").startsWith("urn:schemas-upnp-org:service:AVTransport:") }
    } ?: error("This TV does not advertise DLNA remote playback.")
    val base = URL(document.text("URLBase").ifBlank { description })
    val control = URL(base, service.text("controlURL")).toString().also(validate)
    // RenderingControl must belong to the same device as AVTransport, not an embedded sibling.
    val siblings = service.parentNode.childNodes
    val rendering = (0 until siblings.length).mapNotNull { siblings.item(it) as? Element }
        .firstOrNull { it.text("serviceType").startsWith("urn:schemas-upnp-org:service:RenderingControl:") }
        ?.let {
            // Optional volume support must never break discovery or transport playback.
            runCatching {
                require(it.text("controlURL").isNotBlank() && it.text("SCPDURL").isNotBlank())
                RenderingControl(it.text("serviceType"), URL(base, it.text("controlURL")).toString().also(validate),
                    URL(base, it.text("SCPDURL")).toString().also(validate))
            }.getOrNull()
        }
    val device = service.parentNode.parentNode as Element
    return Renderer(device.text("friendlyName").ifBlank { "TV" }, device.text("UDN").ifBlank { description },
        description, control, service.text("serviceType"), rendering)
}

internal fun volumeRange(document: Element): VolumeRange? {
    val actions = document.getElementsByTagNameNS("*", "action")
    val names = (0 until actions.length).map { (actions.item(it) as Element).text("name") }.toSet()
    if (!names.containsAll(setOf("GetVolume", "SetVolume"))) return null
    val variables = document.getElementsByTagNameNS("*", "stateVariable")
    val volume = (0 until variables.length).map { variables.item(it) as Element }
        .firstOrNull { it.text("name") == "Volume" } ?: return null
    val minimum = volume.text("minimum").toIntOrNull() ?: return null
    val maximum = volume.text("maximum").toIntOrNull() ?: return null
    val step = volume.text("step").let { if (it.isBlank()) 1 else it.toIntOrNull() ?: return null }
    return runCatching { VolumeRange(minimum, maximum, step) }.getOrNull()
}

internal fun xml(value: String): Element {
    require(!value.contains("<!DOCTYPE", ignoreCase = true) && !value.contains("<!ENTITY", ignoreCase = true)) {
        "TV XML contains a prohibited document type."
    }
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true



        isExpandEntityReferences = false
    }
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw org.xml.sax.SAXException("External entities are prohibited") }
    return builder.parse(ByteArrayInputStream(value.toByteArray())).documentElement
}
internal fun Element.text(name: String): String = getElementsByTagNameNS("*", name).item(0)?.textContent.orEmpty()
internal fun escapeXml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
internal fun parseTime(value: String): Long {
    val parts = value.substringBefore('.').split(":").map { it.toLongOrNull() ?: return -1 }
    return if (parts.size == 3) parts[0] * 3600 + parts[1] * 60 + parts[2] else -1
}
internal fun formatTime(seconds: Long): String {
    val value = seconds.coerceAtLeast(0)
    return "%02d:%02d:%02d".format(java.util.Locale.US, value / 3600, value / 60 % 60, value % 60)
}
