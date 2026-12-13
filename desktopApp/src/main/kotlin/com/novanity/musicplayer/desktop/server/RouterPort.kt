package com.novanity.musicplayer.desktop.server

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL

/**
 * Opens a port on the home router with UPnP, so devices on the internet can reach this computer
 * without a tunnel. Most home routers allow it; when one doesn't, the owner forwards the port by
 * hand in the router's settings.
 */
object RouterPort {
    data class Result(val ok: Boolean, val externalIp: String? = null, val message: String = "")

    private val SERVICES = listOf(
        "urn:schemas-upnp-org:service:WANIPConnection:2",
        "urn:schemas-upnp-org:service:WANIPConnection:1",
        "urn:schemas-upnp-org:service:WANPPPConnection:1",
    )

    private data class Gateway(val controlUrl: String, val service: String, val localIp: String)

    /** Maps external [port] to this computer's [port]. Blocking (a few seconds at most). */
    fun open(port: Int): Result {
        val gateway = runCatching { discover() }.getOrNull()
            ?: return Result(false, message = "The router didn't answer UPnP. Forward port $port to this computer in the router's settings.")
        val added = soap(
            gateway, "AddPortMapping",
            "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort><NewProtocol>TCP</NewProtocol>" +
                "<NewInternalPort>$port</NewInternalPort><NewInternalClient>${gateway.localIp}</NewInternalClient>" +
                "<NewEnabled>1</NewEnabled><NewPortMappingDescription>Vanity Player</NewPortMappingDescription>" +
                "<NewLeaseDuration>0</NewLeaseDuration>",
        )
        val ip = soap(gateway, "GetExternalIPAddress", "")?.let { Regex("<NewExternalIPAddress>([^<]*)<").find(it)?.groupValues?.get(1) }
        if (added == null) return Result(false, ip, "The router wouldn't open port $port. Forward it to ${gateway.localIp} in the router's settings.")
        if (ip != null && isPrivate(ip)) {
            return Result(false, ip, "Your internet provider shares one address between many homes (CGNAT), so devices outside can't reach this computer directly.")
        }
        return Result(true, ip, "Port $port is open on the router")
    }

    /** Closes the port again (when sharing stops). */
    fun close(port: Int) {
        runCatching {
            val gateway = discover() ?: return
            soap(gateway, "DeletePortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort><NewProtocol>TCP</NewProtocol>")
        }
    }

    /** 10.x, 172.16-31.x, 192.168.x and the CGNAT range 100.64-127.x can't be reached from the internet. */
    fun isPrivate(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return true
        return p[0] == 10 || p[0] == 127 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) ||
            (p[0] == 100 && p[1] in 64..127) || (p[0] == 169 && p[1] == 254) || p[0] == 0
    }

    private fun discover(): Gateway? {
        DatagramSocket().use { socket ->
            socket.soTimeout = 2500
            val target = InetSocketAddress(InetAddress.getByName("239.255.255.250"), 1900)
            for (st in listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:1", "urn:schemas-upnp-org:device:InternetGatewayDevice:2", "upnp:rootdevice")) {
                val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n".toByteArray()
                socket.send(DatagramPacket(msg, msg.size, target))
            }
            val seen = HashSet<String>()
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                val buf = ByteArray(2048)
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                val text = String(packet.data, 0, packet.length)
                val location = Regex("(?im)^location:\\s*(\\S+)").find(text)?.groupValues?.get(1) ?: continue
                if (!seen.add(location)) continue
                gatewayAt(location)?.let { return it }
            }
        }
        return null
    }

    private fun gatewayAt(location: String): Gateway? {
        val xml = runCatching { (URL(location).openConnection() as HttpURLConnection).apply { connectTimeout = 2000; readTimeout = 3000 }.inputStream.use { String(it.readBytes()) } }.getOrNull() ?: return null
        for (service in SERVICES) {
            val block = Regex("<service>(?:(?!</service>).)*?<serviceType>\\s*${Regex.escape(service)}\\s*</serviceType>(?:(?!</service>).)*</service>", RegexOption.DOT_MATCHES_ALL).find(xml)?.value ?: continue
            val control = Regex("<controlURL>\\s*([^<]+?)\\s*</controlURL>").find(block)?.groupValues?.get(1) ?: continue
            val base = Regex("<URLBase>\\s*([^<]+?)\\s*</URLBase>").find(xml)?.groupValues?.get(1) ?: location
            val controlUrl = URI(base).resolve(control).toString()
            // Our address as the router sees it: the one we use to talk to it.
            val router = URI(controlUrl)
            val localIp = DatagramSocket().use { s ->
                s.connect(InetSocketAddress(router.host, if (router.port > 0) router.port else 80))
                s.localAddress.hostAddress
            }
            return Gateway(controlUrl, service, localIp)
        }
        return null
    }

    private fun soap(gateway: Gateway, action: String, args: String): String? {
        val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="${gateway.service}">$args</u:$action></s:Body></s:Envelope>"""
        return runCatching {
            val c = URL(gateway.controlUrl).openConnection() as HttpURLConnection
            c.connectTimeout = 3000
            c.readTimeout = 5000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            c.setRequestProperty("SOAPAction", "\"${gateway.service}#$action\"")
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode !in 200..299) null else c.inputStream.use { String(it.readBytes()) }
        }.getOrNull()
    }
}
