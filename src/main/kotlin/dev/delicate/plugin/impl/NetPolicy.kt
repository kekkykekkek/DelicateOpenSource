package dev.delicate.plugin.impl

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** Which URLs and addresses a plugin may reach. */
object NetPolicy {
    /** The parsed URL, or why it is refused. */
    fun check(
        url: String,
        hosts: List<String>,
    ): URI {
        val uri =
            try {
                URI(url)
            } catch (e: Exception) {
                throw IllegalArgumentException("not a valid URL")
            }
        require(uri.scheme.equals("https", ignoreCase = true)) { "only https URLs are allowed" }
        require(uri.rawUserInfo == null) { "URLs may not carry a user name or password" }
        require(uri.port == -1 || uri.port == 443) { "only port 443 is allowed" }
        val host = uri.host?.lowercase() ?: throw IllegalArgumentException("URL has no host")
        require(hosts.any { it.equals(host, ignoreCase = true) }) { "$host is not in the plugin's net list" }
        return uri
    }

    /** - Loopback, private, link-local, CGNAT, reserved and their IPv6 forms are out */
    fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return false
        }
        val b = address.address.map { it.toInt() and 0xFF }
        return when (address) {
            is Inet4Address -> publicV4(b)
            is Inet6Address -> publicV6(b)
            else -> false
        }
    }

    private fun publicV4(b: List<Int>): Boolean = when {
        b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 -> false
        b[0] == 100 && b[1] in 64..127 -> false
        b[0] == 169 && b[1] == 254 -> false
        b[0] == 172 && b[1] in 16..31 -> false
        b[0] == 192 && b[1] == 168 -> false
        b[0] == 192 && b[1] == 0 && b[2] == 0 -> false
        b[0] == 192 && b[1] == 0 && b[2] == 2 -> false
        b[0] == 198 && b[1] in 18..19 -> false
        b[0] == 198 && b[1] == 51 && b[2] == 100 -> false
        b[0] == 203 && b[1] == 0 && b[2] == 113 -> false
        else -> true
    }

    private fun publicV6(b: List<Int>): Boolean {
        if ((b[0] and 0xFE) == 0xFC) return false
        if (b[0] == 0xFE && (b[1] and 0xC0) == 0x80) return false
        if (b.subList(0, 10).all { it == 0 } && b[10] == 0xFF && b[11] == 0xFF) return publicV4(b.subList(12, 16))
        if (b.subList(0, 12).all { it == 0 }) return false
        if (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B) return publicV4(b.subList(12, 16))
        if (b[0] == 0x20 && b[1] == 0x02) return publicV4(b.subList(2, 6))
        if (b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0D && b[3] == 0xB8) return false
        return true
    }
}
