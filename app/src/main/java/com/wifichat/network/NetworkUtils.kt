package com.wifichat.network

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Discovers the active WLAN/AP IPv4 address for local Wi-Fi hosting,
 * filtering out loopback, link-local, and cellular/mobile interfaces.
 */
object NetworkUtils {
    private val PREFERRED_PREFIXES = listOf("wlan", "ap", "swlan", "softap", "eth")
    private val EXCLUDED_PREFIXES = listOf("rmnet", "ccmni", "pdp", "tun", "ppp", "lo", "dummy", "v4-")

    fun getLocalIpv4Address(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                if (EXCLUDED_PREFIXES.any { name.startsWith(it) }) continue

                val priority = PREFERRED_PREFIXES.indexOfFirst { name.startsWith(it) }
                    .let { if (it == -1) 100 else it }

                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isPrivateLanIp(ip)) {
                            candidates.add(priority to ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return "127.0.0.1"
        }

        return candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
    }

    private fun isPrivateLanIp(ip: String): Boolean {
        return ip.startsWith("192.168.") ||
            ip.startsWith("10.") ||
            Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\.").containsMatchIn(ip)
    }
}
