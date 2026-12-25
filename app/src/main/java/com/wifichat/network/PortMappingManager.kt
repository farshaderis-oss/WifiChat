package com.wifichat.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin UPnP IGD (SSDP + SOAP) and NAT-PMP (RFC 6886) port mapper.
 * Zero external/native libraries — designed to stay 100% reliable on Android API 26+ and GitHub Actions.
 */
object PortMappingManager {
    private const val SSDP_ADDRESS = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val NAT_PMP_PORT = 5351
    private const val DEFAULT_LEASE_SECONDS = 3600

    data class MappingResult(
        val success: Boolean,
        val protocol: String, // "UPnP-IGD" | "NAT-PMP" | "NONE"
        val externalIp: String? = null,
        val externalPort: Int = 0,
        val internalPort: Int = 0,
        val detail: String
    )

    private data class UpnpControlEndpoint(
        val controlUrl: String,
        val serviceType: String
    )

    @Volatile
    private var lastUpnpEndpoint: UpnpControlEndpoint? = null

    @Volatile
    private var lastMappedPort: Int = 0

    @Volatile
    private var lastProtocol: String = "NONE"

    @Volatile
    private var lastGatewayIp: String? = null

    suspend fun openPortMapping(
        localIp: String,
        internalPort: Int,
        externalPort: Int = internalPort,
        description: String = "WIFIChat PQC Server"
    ): MappingResult = withContext(Dispatchers.IO) {
        if (!PublicIpDiscovery.isValidIpv4(localIp) || localIp == "127.0.0.1") {
            return@withContext MappingResult(false, "NONE", detail = "No active LAN IPv4 address")
        }

        // 1. Try UPnP IGD (most home Wi-Fi routers/modems)
        val upnpResult = tryUpnpMap(localIp, internalPort, externalPort, description)
        if (upnpResult.success) {
            lastMappedPort = externalPort
            lastProtocol = "UPnP-IGD"
            return@withContext upnpResult
        }

        // 2. Fallback to NAT-PMP (RFC 6886) toward inferred gateway (.1)
        val natPmpResult = tryNatPmpMap(localIp, internalPort, externalPort)
        if (natPmpResult.success) {
            lastMappedPort = externalPort
            lastProtocol = "NAT-PMP"
            return@withContext natPmpResult
        }

        MappingResult(
            success = false,
            protocol = "NONE",
            externalIp = upnpResult.externalIp ?: natPmpResult.externalIp,
            detail = "Router did not accept UPnP (${upnpResult.detail}) or NAT-PMP (${natPmpResult.detail})"
        )
    }

    suspend fun removePortMapping() = withContext(Dispatchers.IO) {
        val port = lastMappedPort
        if (port <= 0) return@withContext

        when (lastProtocol) {
            "UPnP-IGD" -> {
                val ep = lastUpnpEndpoint ?: return@withContext
                runCatching {
                    val soap = """
                        <?xml version="1.0"?>
                        <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                          <s:Body>
                            <u:DeletePortMapping xmlns:u="${ep.serviceType}">
                              <NewRemoteHost></NewRemoteHost>
                              <NewExternalPort>$port</NewExternalPort>
                              <NewProtocol>TCP</NewProtocol>
                            </u:DeletePortMapping>
                          </s:Body>
                        </s:Envelope>
                    """.trimIndent()
                    sendSoapAction(ep.controlUrl, "${ep.serviceType}#DeletePortMapping", soap)
                }
            }
            "NAT-PMP" -> {
                val gw = lastGatewayIp ?: return@withContext
                runCatching { sendNatPmpMapping(gw, port, port, 0) }
            }
        }
        lastMappedPort = 0
        lastProtocol = "NONE"
    }

    private fun tryUpnpMap(
        localIp: String,
        internalPort: Int,
        externalPort: Int,
        description: String
    ): MappingResult {
        val location = discoverUpnpLocation()
            ?: return MappingResult(false, "UPnP-IGD", detail = "No UPnP IGD router replied to SSDP")

        val endpoint = fetchControlEndpoint(location)
            ?: return MappingResult(false, "UPnP-IGD", detail = "Router XML lacks WANIPConnection/WANPPPConnection")

        lastUpnpEndpoint = endpoint
        val externalIp = fetchUpnpExternalIp(endpoint)

        val soap = """
            <?xml version="1.0"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:AddPortMapping xmlns:u="${endpoint.serviceType}">
                  <NewRemoteHost></NewRemoteHost>
                  <NewExternalPort>$externalPort</NewExternalPort>
                  <NewProtocol>TCP</NewProtocol>
                  <NewInternalPort>$internalPort</NewInternalPort>
                  <NewInternalClient>$localIp</NewInternalClient>
                  <NewEnabled>1</NewEnabled>
                  <NewPortMappingDescription>$description</NewPortMappingDescription>
                  <NewLeaseDuration>$DEFAULT_LEASE_SECONDS</NewLeaseDuration>
                </u:AddPortMapping>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val (code, body) = sendSoapAction(endpoint.controlUrl, "${endpoint.serviceType}#AddPortMapping", soap)
        return if (code in 200..299) {
            MappingResult(
                success = true,
                protocol = "UPnP-IGD",
                externalIp = externalIp,
                externalPort = externalPort,
                internalPort = internalPort,
                detail = "UPnP port TCP $externalPort -> $localIp:$internalPort opened (lease ${DEFAULT_LEASE_SECONDS}s)"
            )
        } else {
            val fault = Regex("<errorDescription>([^<]+)</errorDescription>").find(body)?.groupValues?.get(1)
            MappingResult(
                success = false,
                protocol = "UPnP-IGD",
                externalIp = externalIp,
                detail = fault ?: "HTTP $code from router"
            )
        }
    }

    private fun discoverUpnpLocation(): String? {
        val searchTargets = listOf(
            "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
            "urn:schemas-upnp-org:service:WANIPConnection:1",
            "urn:schemas-upnp-org:service:WANPPPConnection:1"
        )
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply { soTimeout = 2000 }
            val multicast = InetAddress.getByName(SSDP_ADDRESS)

            for (st in searchTargets) {
                val msg = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: $st\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                socket.send(DatagramPacket(msg, msg.size, multicast, SSDP_PORT))
            }

            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + 2500L
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val text = String(packet.data, 0, packet.length, StandardCharsets.US_ASCII)
                val locMatch = Regex("(?im)^LOCATION:\\s*(http://\\S+)").find(text)
                if (locMatch != null) {
                    return locMatch.groupValues[1].trim()
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }

    private fun fetchControlEndpoint(locationUrl: String): UpnpControlEndpoint? {
        var conn: HttpURLConnection? = null
        return try {
            val baseUrl = URL(locationUrl)
            conn = (baseUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                requestMethod = "GET"
            }
            if (conn.responseCode !in 200..299) return null
            val xml = conn.inputStream.bufferedReader().use { it.readText() }

            val serviceRegex = Regex(
                "<serviceType>\\s*(urn:schemas-upnp-org:service:WAN(?:IP|PPP)Connection:\\d+)\\s*</serviceType>.*?<controlURL>\\s*([^<]+)\\s*</controlURL>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            )
            val match = serviceRegex.find(xml) ?: return null
            val serviceType = match.groupValues[1].trim()
            val rawControl = match.groupValues[2].trim()
            val resolved = URL(baseUrl, rawControl).toString()
            UpnpControlEndpoint(controlUrl = resolved, serviceType = serviceType)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchUpnpExternalIp(endpoint: UpnpControlEndpoint): String? {
        val soap = """
            <?xml version="1.0"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:GetExternalIPAddress xmlns:u="${endpoint.serviceType}"></u:GetExternalIPAddress>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val (code, body) = sendSoapAction(endpoint.controlUrl, "${endpoint.serviceType}#GetExternalIPAddress", soap)
        if (code !in 200..299) return null
        val ip = Regex("<NewExternalIPAddress>\\s*([^<]+)\\s*</NewExternalIPAddress>", RegexOption.IGNORE_CASE)
            .find(body)?.groupValues?.get(1)?.trim()
        return ip?.takeIf { PublicIpDiscovery.isValidIpv4(it) && it != "0.0.0.0" }
    }

    private fun sendSoapAction(url: String, soapAction: String, body: String): Pair<Int, String> {
        var conn: HttpURLConnection? = null
        return try {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPAction", "\"$soapAction\"")
                setRequestProperty("Content-Length", bytes.size.toString())
            }
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it)).use { r -> r.readText() } } ?: ""
            code to text
        } catch (e: Exception) {
            0 to (e.message ?: "SOAP error")
        } finally {
            conn?.disconnect()
        }
    }

    private fun tryNatPmpMap(localIp: String, internalPort: Int, externalPort: Int): MappingResult {
        val parts = localIp.split(".")
        if (parts.size != 4) return MappingResult(false, "NAT-PMP", detail = "Invalid local IP")
        val gateway = "${parts[0]}.${parts[1]}.${parts[2]}.1"
        lastGatewayIp = gateway

        val extIp = queryNatPmpExternalIp(gateway)
        val mappedExtPort = sendNatPmpMapping(gateway, internalPort, externalPort, DEFAULT_LEASE_SECONDS)
        return if (mappedExtPort != null && mappedExtPort > 0) {
            MappingResult(
                success = true,
                protocol = "NAT-PMP",
                externalIp = extIp,
                externalPort = mappedExtPort,
                internalPort = internalPort,
                detail = "NAT-PMP TCP $mappedExtPort -> $localIp:$internalPort opened"
            )
        } else {
            MappingResult(false, "NAT-PMP", externalIp = extIp, detail = "No NAT-PMP reply from $gateway")
        }
    }

    private fun queryNatPmpExternalIp(gateway: String): String? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply { soTimeout = 1500 }
            val req = byteArrayOf(0, 0) // version 0, opcode 0 (external address)
            socket.send(DatagramPacket(req, req.size, InetAddress.getByName(gateway), NAT_PMP_PORT))
            val buf = ByteArray(16)
            val resp = DatagramPacket(buf, buf.size)
            socket.receive(resp)
            if (resp.length >= 12 && (buf[1].toInt() and 0xFF) == 128) {
                val resCode = ByteBuffer.wrap(buf, 2, 2).short.toInt()
                if (resCode == 0) {
                    val b0 = buf[8].toInt() and 0xFF
                    val b1 = buf[9].toInt() and 0xFF
                    val b2 = buf[10].toInt() and 0xFF
                    val b3 = buf[11].toInt() and 0xFF
                    "$b0.$b1.$b2.$b3".takeIf { it != "0.0.0.0" }
                } else null
            } else null
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }

    private fun sendNatPmpMapping(gateway: String, internalPort: Int, externalPort: Int, leaseSeconds: Int): Int? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply { soTimeout = 1800 }
            val req = ByteBuffer.allocate(12).apply {
                put(0) // version
                put(2) // opcode 2 = TCP mapping
                putShort(0) // reserved
                putShort(internalPort.toShort())
                putShort(externalPort.toShort())
                putInt(leaseSeconds)
            }.array()
            socket.send(DatagramPacket(req, req.size, InetAddress.getByName(gateway), NAT_PMP_PORT))
            val buf = ByteArray(16)
            val resp = DatagramPacket(buf, buf.size)
            socket.receive(resp)
            if (resp.length >= 16 && (buf[1].toInt() and 0xFF) == 130) {
                val bb = ByteBuffer.wrap(buf, 2, 14)
                val resCode = bb.short.toInt()
                bb.int // epoch
                bb.short // internal port
                val mappedPort = bb.short.toInt() and 0xFFFF
                if (resCode == 0) mappedPort else null
            } else null
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }
}
