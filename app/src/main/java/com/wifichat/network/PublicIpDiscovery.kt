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
import java.security.SecureRandom

/**
 * Zero-dependency public IP discovery (RFC 5389 STUN over UDP with HTTPS fallback),
 * accurate CGNAT detection (RFC 6598 + double-NAT comparison), and external reachability probing.
 */
object PublicIpDiscovery {
    private const val STUN_MAGIC_COOKIE = 0x2112A442
    private const val STUN_BINDING_REQUEST = 0x0001
    private const val STUN_BINDING_RESPONSE = 0x0101
    private const val ATTR_MAPPED_ADDRESS = 0x0001
    private const val ATTR_XOR_MAPPED_ADDRESS = 0x0020

    private val STUN_SERVERS = listOf(
        "stun.l.google.com" to 19302,
        "stun1.l.google.com" to 19302,
        "stun.cloudflare.com" to 3478
    )

    private val HTTPS_IP_ENDPOINTS = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
        "https://icanhazip.com"
    )

    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    data class ReachabilityProbe(
        val reachable: Boolean,
        val latencyMs: Long,
        val httpCode: Int = 0,
        val message: String
    )

    suspend fun discoverPublicIp(): String? = withContext(Dispatchers.IO) {
        // 1. Try lightweight RFC 5389 STUN over UDP first
        for ((host, port) in STUN_SERVERS) {
            val ip = queryStunServer(host, port)
            if (ip != null && isValidIpv4(ip)) return@withContext ip
        }
        // 2. Fallback to simple HTTPS IP echo endpoints
        for (endpoint in HTTPS_IP_ENDPOINTS) {
            val ip = fetchHttpsIp(endpoint)
            if (ip != null && isValidIpv4(ip)) return@withContext ip
        }
        null
    }

    private fun queryStunServer(host: String, port: Int): String? {
        var socket: DatagramSocket? = null
        return try {
            val addr = InetAddress.getByName(host)
            val txId = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val req = ByteBuffer.allocate(20).apply {
                putShort(STUN_BINDING_REQUEST.toShort())
                putShort(0) // message length
                putInt(STUN_MAGIC_COOKIE)
                put(txId)
            }.array()

            socket = DatagramSocket().apply { soTimeout = 2200 }
            socket.send(DatagramPacket(req, req.size, addr, port))

            val respBuf = ByteArray(512)
            val packet = DatagramPacket(respBuf, respBuf.size)
            socket.receive(packet)

            parseStunResponse(respBuf, packet.length, txId)
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }

    private fun parseStunResponse(buf: ByteArray, length: Int, expectedTxId: ByteArray): String? {
        if (length < 20) return null
        val bb = ByteBuffer.wrap(buf, 0, length)
        val msgType = bb.short.toInt() and 0xFFFF
        val msgLen = bb.short.toInt() and 0xFFFF
        val cookie = bb.int
        if (msgType != STUN_BINDING_RESPONSE || cookie != STUN_MAGIC_COOKIE) return null

        val rxTxId = ByteArray(12)
        bb.get(rxTxId)
        if (!rxTxId.contentEquals(expectedTxId)) return null

        val end = minOf(length, 20 + msgLen)
        var fallbackMapped: String? = null
        while (bb.position() + 4 <= end) {
            val attrType = bb.short.toInt() and 0xFFFF
            val attrLen = bb.short.toInt() and 0xFFFF
            if (bb.position() + attrLen > end) break
            val attrStart = bb.position()

            if ((attrType == ATTR_XOR_MAPPED_ADDRESS || attrType == ATTR_MAPPED_ADDRESS) && attrLen >= 8) {
                val reserved = bb.get()
                val family = bb.get().toInt() and 0xFF
                bb.short // port
                if (family == 0x01) { // IPv4
                    val b0 = bb.get().toInt() and 0xFF
                    val b1 = bb.get().toInt() and 0xFF
                    val b2 = bb.get().toInt() and 0xFF
                    val b3 = bb.get().toInt() and 0xFF
                    val ip = if (attrType == ATTR_XOR_MAPPED_ADDRESS) {
                        "${b0 xor 0x21}.${b1 xor 0x12}.${b2 xor 0xA4}.${b3 xor 0x42}"
                    } else {
                        "$b0.$b1.$b2.$b3"
                    }
                    if (reserved.toInt() == 0 && attrType == ATTR_XOR_MAPPED_ADDRESS) {
                        return ip
                    } else if (attrType == ATTR_XOR_MAPPED_ADDRESS) {
                        return ip
                    } else {
                        fallbackMapped = ip
                    }
                }
            }
            // Attributes are padded to 4-byte boundaries
            val paddedLen = (attrLen + 3) and 3.inv()
            bb.position(minOf(end, attrStart + paddedLen))
        }
        return fallbackMapped
    }

    private fun fetchHttpsIp(endpoint: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
                requestMethod = "GET"
                setRequestProperty("User-Agent", "WIFIChat/3.0")
            }
            if (conn.responseCode in 200..299) {
                BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                    reader.readLine()?.trim()
                }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    fun isValidIpv4(ip: String): Boolean {
        val m = IPV4_REGEX.matchEntire(ip.trim()) ?: return false
        return m.groupValues.drop(1).all { it.toIntOrNull() in 0..255 }
    }

    /**
     * Checks RFC 6598 (100.64.0.0/10) Carrier-Grade NAT and RFC 1918 private address ranges.
     */
    fun isPrivateOrCgnatIpv4(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val m = IPV4_REGEX.matchEntire(ip.trim()) ?: return false
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toInt()
        return when {
            a == 10 -> true
            a == 127 -> true
            a == 100 && b in 64..127 -> true // CGNAT RFC 6598
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            else -> false
        }
    }

    /**
     * Compares STUN public IP against router-reported WAN IP (from UPnP/NAT-PMP).
     * If router WAN IP is private/CGNAT or differs from STUN public IP, host is behind CGNAT/double NAT.
     */
    fun isBehindCgnat(routerWanIp: String?, publicIp: String?): Boolean {
        if (!routerWanIp.isNullOrBlank() && isPrivateOrCgnatIpv4(routerWanIp)) return true
        if (!routerWanIp.isNullOrBlank() && !publicIp.isNullOrBlank() && routerWanIp != publicIp) return true
        if (routerWanIp.isNullOrBlank() && isPrivateOrCgnatIpv4(publicIp)) return true
        return false
    }

    suspend fun testExternalReachability(baseUrl: String): ReachabilityProbe = withContext(Dispatchers.IO) {
        val clean = baseUrl.trim().trimEnd('/')
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return@withContext ReachabilityProbe(false, 0L, 0, "URL must start with http:// or https://")
        }
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            val target = URL("$clean/api/health")
            conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
                requestMethod = "GET"
                setRequestProperty("User-Agent", "WIFIChat-Probe/3.0")
            }
            val code = conn.responseCode
            val latency = System.currentTimeMillis() - start
            if (code in 200..299) {
                ReachabilityProbe(true, latency, code, "Reachable externally ($code) in ${latency}ms")
            } else {
                ReachabilityProbe(false, latency, code, "Responded with HTTP $code in ${latency}ms")
            }
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ReachabilityProbe(
                false,
                latency,
                0,
                "Unreachable (${e.javaClass.simpleName}: ${e.message ?: "timeout"}). Check UPnP/router firewall or CGNAT."
            )
        } finally {
            conn?.disconnect()
        }
    }
}
