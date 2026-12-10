package org.fcitx.fcitx5.android.clipboardsync

import java.util.Locale

/**
 * Pure Kotlin (no Android types) helpers for the sync server address.
 * Never performs DNS lookups: host classification works on the literal text only.
 */
object ServerTransportPolicy {

    /**
     * Addresses that older builds prefilled as defaults. A stored value equal to one of these is
     * treated as blank, because the user never entered it (or the default was saved implicitly).
     */
    private val LEGACY_PLACEHOLDER_ADDRESSES = setOf(
        "http://192.168.10.45:5033",
        "http://192.168.10.45:8899",
        "http://192.168.10.45:8080"
    )

    /** Returns the trimmed address, or "" when it is blank or equals a legacy placeholder. */
    fun effectiveAddress(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val normalized = trimmed.trimEnd('/')
        return if (LEGACY_PLACEHOLDER_ADDRESSES.any { it.equals(normalized, ignoreCase = true) }) {
            ""
        } else {
            trimmed
        }
    }

    /** True when the address is served over plain HTTP. Schemeless addresses count, because SyncClient prefixes http://. */
    fun isCleartext(address: String): Boolean {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return false
        return !trimmed.lowercase(Locale.ROOT).startsWith("https://")
    }

    /** True when HTTP is used toward a host that is not loopback, private LAN, or *.local. */
    fun shouldWarnAboutCleartext(address: String): Boolean {
        if (address.isBlank() || !isCleartext(address)) return false
        return !isLocalNetworkHost(extractHost(address))
    }

    /** Extracts the host part of an address (no scheme, userinfo, port, or path). Returns "" when absent. */
    fun extractHost(address: String): String {
        var rest = address.trim()
        val schemeEnd = rest.indexOf("://")
        if (schemeEnd >= 0) {
            rest = rest.substring(schemeEnd + 3)
        }
        rest = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        return if (rest.startsWith("[")) {
            rest.substring(1).substringBefore(']', missingDelimiterValue = "")
        } else {
            rest.substringBefore(':')
        }
    }

    /** True for loopback, private LAN (RFC 1918 and fc00::/7), link-local IPv6 (fe80::/10), and *.local names. */
    fun isLocalNetworkHost(rawHost: String): Boolean {
        val host = rawHost.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true
        if (host.contains(':')) return isLocalIpv6(host)
        val octets = parseIpv4(host) ?: return false
        return isLocalIpv4(octets)
    }

    private fun parseIpv4(text: String): IntArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (index in 0 until 4) {
            val part = parts[index]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            // Leading zeros are ambiguous (octal in some parsers); treat such text as a non-IP name.
            if (part.length > 1 && part.startsWith('0')) return null
            val value = part.toInt()
            if (value > 255) return null
            octets[index] = value
        }
        return octets
    }

    private fun isLocalIpv4(octets: IntArray): Boolean {
        val first = octets[0]
        val second = octets[1]
        return first == 10 ||
            first == 127 ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168)
    }

    private fun isLocalIpv6(text: String): Boolean {
        val groups = parseIpv6Groups(text.substringBefore('%')) ?: return false
        // IPv4-mapped ::ffff:a.b.c.d is judged by its IPv4 address.
        if (groups.take(5).all { it == 0 } && groups[5] == 0xffff) {
            val mapped = intArrayOf(groups[6] shr 8, groups[6] and 0xff, groups[7] shr 8, groups[7] and 0xff)
            return isLocalIpv4(mapped)
        }
        if (groups.take(7).all { it == 0 } && groups[7] == 1) return true // ::1
        if ((groups[0] and 0xfe00) == 0xfc00) return true // fc00::/7 unique local
        if ((groups[0] and 0xffc0) == 0xfe80) return true // fe80::/10 link-local
        return false
    }

    /** Expands an IPv6 literal (with optional "::" and trailing dotted IPv4) into eight 16-bit groups. */
    private fun parseIpv6Groups(input: String): IntArray? {
        var text = input
        val lastColon = text.lastIndexOf(':')
        if (lastColon < 0) return null
        val tail = text.substring(lastColon + 1)
        if (tail.contains('.')) {
            val v4 = parseIpv4(tail) ?: return null
            text = text.substring(0, lastColon + 1) +
                ((v4[0] shl 8) or v4[1]).toString(16) + ":" +
                ((v4[2] shl 8) or v4[3]).toString(16)
        }
        val halves = text.split("::")
        if (halves.size > 2) return null
        val head = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
        val filled: List<String> = if (halves.size == 2) {
            val tailGroups = if (halves[1].isEmpty()) emptyList() else halves[1].split(':')
            val missing = 8 - head.size - tailGroups.size
            if (missing < 1) return null
            head + List(missing) { "0" } + tailGroups
        } else {
            head
        }
        if (filled.size != 8) return null
        val result = IntArray(8)
        for (index in 0 until 8) {
            val group = filled[index]
            if (group.isEmpty() || group.length > 4 || !group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return null
            }
            result[index] = group.toInt(16)
        }
        return result
    }
}
