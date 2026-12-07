package com.multibypass.app.core.tgproxy

/**
 * Known Telegram DC and CDN IPv4 CIDR subnets used for transparent routing
 * without configuring any proxy settings inside Telegram clients.
 */
object TelegramIpRanges {
    private data class Cidr(val network: Long, val mask: Long)

    // Official Telegram AS62041, AS62014, AS59930, AS44907, AS211157 IPv4 prefixes
    private val cidrs = listOf(
        parseCidr("149.154.160.0", 20),
        parseCidr("91.108.4.0", 22),
        parseCidr("91.108.8.0", 22),
        parseCidr("91.108.12.0", 22),
        parseCidr("91.108.16.0", 22),
        parseCidr("91.108.20.0", 22),
        parseCidr("91.108.56.0", 22),
        parseCidr("91.105.192.0", 23),
        parseCidr("95.161.64.0", 20),
        parseCidr("185.76.151.0", 24)
    )

    private fun parseCidr(ip: String, prefixLen: Int): Cidr {
        val addr = ipv4ToLong(ip) ?: 0L
        val mask = if (prefixLen == 0) 0L else (-1L shl (32 - prefixLen)) and 0xFFFF_FFFFL
        return Cidr(addr and mask, mask)
    }

    private fun ipv4ToLong(ip: String): Long? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        var result = 0L
        for (part in parts) {
            val octet = part.toIntOrNull() ?: return null
            if (octet !in 0..255) return null
            result = (result shl 8) or octet.toLong()
        }
        return result and 0xFFFF_FFFFL
    }

    fun isTelegramIp(ip: String): Boolean {
        val clean = ip.trim().lowercase()
        val addr = ipv4ToLong(clean)
        if (addr != null) {
            for (cidr in cidrs) {
                if ((addr and cidr.mask) == cidr.network) {
                    return true
                }
            }
            return false
        }
        return clean.startsWith("2001:b28:f23d:") ||
            clean.startsWith("2001:0b28:f23d:") ||
            clean.startsWith("2001:b28:f23f:") ||
            clean.startsWith("2001:0b28:f23f:") ||
            clean.startsWith("2001:b28:f23c:") ||
            clean.startsWith("2001:0b28:f23c:") ||
            clean.startsWith("2001:67c:4e8:") ||
            clean.startsWith("2001:067c:04e8:") ||
            clean.startsWith("2a0a:f280:")
    }
}
