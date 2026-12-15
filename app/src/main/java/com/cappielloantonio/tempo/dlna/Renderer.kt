package com.cappielloantonio.tempo.dlna

import android.net.LinkAddress
import android.text.TextUtils
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.net.*
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
    .followRedirects(false).callTimeout(4, TimeUnit.SECONDS).build()

internal data class Renderer(val name: String, val address: InetAddress,
                             val control: HttpUrl, val service: String, val model: String) {
    fun send(action: String, url: String = "") {
        val args = when (action) {
            "SetAVTransportURI" -> "<CurrentURI>${TextUtils.htmlEncode(url)}</CurrentURI><CurrentURIMetaData/>"
            "Play" -> "<Speed>1</Speed>"
            else -> ""
        }
        val xml = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
            s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
            <s:Body><u:$action xmlns:u="$service"><InstanceID>0</InstanceID>$args</u:$action></s:Body>
            </s:Envelope>"""
        val req = Request.Builder().url(control).header("SOAPAction", "\"$service#$action\"")
            .post(xml.toRequestBody("text/xml; charset=utf-8".toMediaType())).build()
        client.newCall(req).execute().use { check(it.isSuccessful) }
    }
}

private fun Element.value(tag: String) =
    getElementsByTagNameNS("*", tag).item(0)?.textContent?.trim().orEmpty()

// Never follow a device advertisement to a different host.
private fun HttpUrl.checked(peer: InetAddress): HttpUrl {
    require(host == peer.hostAddress && username.isEmpty() && password.isEmpty())
    return this
}

private fun describe(location: String, peer: InetAddress): Renderer? {
    val url = location.toHttpUrlOrNull()?.checked(peer) ?: return null
    val bytes = client.newCall(Request.Builder().url(url).build()).execute().use {
        check(it.isSuccessful)
        val source = it.body.source()
        require(!source.request(262144L))
        source.readByteArray()
    }
    val xml = bytes.toString(Charsets.UTF_8)
    require("<!DOCTYPE" !in xml && '\u0000' !in xml)
    val root = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(org.xml.sax.InputSource(xml.reader())).documentElement
    val base = root.value("URLBase").toHttpUrlOrNull()?.checked(peer) ?: url
    val services = root.getElementsByTagNameNS("*", "service")
    for (i in 0 until services.length) {
        val node = services.item(i) as Element
        val type = node.value("serviceType")
        if (!type.matches(Regex("urn:schemas-upnp-org:service:AVTransport:[0-9]+"))) continue
        val control = base.resolve(node.value("controlURL"))?.checked(peer) ?: continue
        val model = listOf(root.value("manufacturer"), root.value("modelName"))
            .filter { it.isNotBlank() }.distinct().joinToString(" ").take(100)
        return Renderer(root.value("friendlyName").take(64), peer, control, type, model)
    }
    return null
}

internal fun discover(link: LinkAddress, found: (Renderer) -> Unit) {
    val target = "urn:schemas-upnp-org:device:MediaRenderer:1"
    val query = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n" +
        "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $target\r\n\r\n").toByteArray()
    val replies = linkedSetOf<Pair<InetAddress, String>>()
    DatagramSocket(0, link.address).use { socket ->
        socket.soTimeout = 350
        repeat(2) { socket.send(DatagramPacket(query, query.size, InetAddress.getByName("239.255.255.250"), 1900)) }
        val until = System.nanoTime() + 2600000000L
        while (System.nanoTime() < until && replies.size < 64 && !Thread.currentThread().isInterrupted) {
            val packet = DatagramPacket(ByteArray(8192), 8192)
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
            val peer = packet.address
            if (peer !is Inet4Address || peer == link.address || !peer.isSiteLocalAddress) continue
            if ((0 until link.prefixLength).any { bit ->
                val diff = peer.address[bit/8].toInt() xor link.address.address[bit/8].toInt()
                diff and (128 shr (bit%8)) != 0
            }) continue
            advertisement(peer, String(packet.data, 0, packet.length))?.let { replies.add(it) }
        }
    }
    for ((peer, location) in replies) {
        if (Thread.currentThread().isInterrupted) break
        runCatching { describe(location, peer) }.getOrNull()?.let(found)
    }
}

// Music Assistant advertises one description URL per player on the same host.
internal fun advertisement(peer: InetAddress, response: String): Pair<InetAddress, String>? {
    val header = response.lineSequence().firstOrNull { it.startsWith("location:", true) } ?: return null
    val url = header.substringAfter(':').trim().toHttpUrlOrNull() ?: return null
    if (url.host != peer.hostAddress) return null
    return peer to url.toString()
}
