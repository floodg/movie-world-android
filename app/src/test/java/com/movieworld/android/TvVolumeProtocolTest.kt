package com.movieworld.android

import org.junit.Assert.*
import org.junit.Test

class TvVolumeProtocolTest {
    private val transport = """<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <controlURL>/transport</controlURL></service>"""
    private val rendering = """<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <controlURL>volume</controlURL><SCPDURL>/volume.xml</SCPDURL></service>"""
    private fun description(extra: String = rendering) = xml("""<root xmlns="urn:schemas-upnp-org:device-1-0">
        <URLBase>http://192.168.0.50:9197/device/</URLBase><device><friendlyName>Samsung</friendlyName>
        <UDN>uuid:tv</UDN><serviceList>$transport$extra</serviceList></device></root>""")
    private fun scpd(max: String = "100", step: String = "1", actions: String = "GetVolume,SetVolume") = xml("""
        <scpd xmlns="urn:schemas-upnp-org:service-1-0"><actionList>
        ${actions.split(',').joinToString("") { "<action><name>$it</name></action>" }}</actionList>
        <serviceStateTable><stateVariable><name>Volume</name><dataType>ui2</dataType><allowedValueRange>
        <minimum>0</minimum><maximum>$max</maximum><step>$step</step></allowedValueRange>
        </stateVariable></serviceStateTable></scpd>""")

    @Test fun discoversOptionalVolumeServiceAndResolvesAndValidatesBothUrls() {
        val checked = mutableListOf<String>()
        val tv = parseRenderer(description(), "http://192.168.0.50/root.xml") { checked += it }
        assertEquals("uuid:tv", tv.id)
        assertEquals("http://192.168.0.50:9197/device/volume", tv.renderingControl!!.control)
        assertEquals("http://192.168.0.50:9197/volume.xml", tv.renderingControl.description)
        assertEquals(3, checked.size)
        assertNull(parseRenderer(description(""), "http://192.168.0.50/root.xml") {}.renderingControl)
    }

    @Test fun rejectedOptionalEndpointDoesNotBreakTransportDiscovery() {
        val tv = parseRenderer(description(), "http://192.168.0.50/root.xml") {
            require(it.endsWith("/transport"))
        }
        assertNotNull(tv.control)
        assertNull(tv.renderingControl)
    }

    @Test fun embeddedDeviceVolumeIsNotUsedForAnotherTransport() {
        val document = description("")
        val embedded = document.ownerDocument.createElement("deviceList")
        val nested = document.ownerDocument.createElement("device")
        nested.appendChild(document.ownerDocument.importNode(xml("<serviceList>$rendering</serviceList>"), true))
        embedded.appendChild(nested)
        document.getElementsByTagNameNS("*", "device").item(0).appendChild(embedded)
        assertNull(parseRenderer(document, "http://192.168.0.50/root.xml") {}.renderingControl)
    }

    @Test fun advertisedRangeAndStepAreRespectedAndInvalidCapabilitiesRejected() {
        val range = volumeRange(scpd(max = "80", step = "2"))!!
        assertEquals(22, range.adjust(20, 1))
        assertEquals(80, range.adjust(79, 1000))
        assertEquals(0, range.adjust(1, -1000))
        assertNull(volumeRange(scpd(actions = "GetVolume")))
        assertNull(volumeRange(scpd(max = "garbage")))
        assertNull(volumeRange(scpd(step = "0")))
        assertNull(volumeRange(scpd(max = "65536")))
    }

    @Test fun volumeSoapUsesMasterAndDoesNotChangeTransport() {
        val body = soapBody("urn:schemas-upnp-org:service:RenderingControl:1", "SetVolume",
            mapOf("Channel" to "Master", "DesiredVolume" to "18"))
        val request = xml(body)
        assertEquals("0", request.text("InstanceID"))
        assertEquals("Master", request.text("Channel"))
        assertEquals("18", request.text("DesiredVolume"))
        assertEquals(1, request.getElementsByTagNameNS("urn:schemas-upnp-org:service:RenderingControl:1", "SetVolume").length)
        assertFalse(body.contains("AVTransport"))
    }
}
