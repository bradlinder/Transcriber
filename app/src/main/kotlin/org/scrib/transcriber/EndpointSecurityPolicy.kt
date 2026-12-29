package org.scrib.transcriber

import java.net.InetAddress
import java.net.URI

internal object EndpointSecurityPolicy {

    const val CLEARTEXT_DENIED_MESSAGE =
        "Cleartext http:// is only allowed for local or private network hosts. Use https:// for remote servers."

    fun validateEndpointUrl(url: String) {
        val trimmed = url.trim()
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid server address: $trimmed", e)
        }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "https" || scheme == "http") {
            "The address must start with https:// or http://"
        }
        val host = uri.host
        require(!host.isNullOrBlank()) {
            "Enter a valid server host name or IP address"
        }
        if (scheme == "https") return
        require(isPrivateOrLoopbackHost(host)) { CLEARTEXT_DENIED_MESSAGE }
    }

    fun isPrivateOrLoopbackHost(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
            return true
        }
        if (isPrivateOrLoopbackIpv4(host)) {
            return true
        }
        // Only pass literal IPv6 addresses to InetAddress.getByName so no DNS lookup is triggered.
        if (host.contains(':')) {
            return runCatching {
                val addr = InetAddress.getByName(host)
                val bytes = addr.address
                addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    (bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC) // ULA fc00::/7
            }.getOrDefault(false)
        }
        return false
    }

    private fun isPrivateOrLoopbackIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
            octets[i] = value
        }
        val a = octets[0]
        val b = octets[1]
        return a == 127 || // 127.0.0.0/8 loopback
            a == 10 || // 10.0.0.0/8 RFC 1918
            (a == 172 && b in 16..31) || // 172.16.0.0/12 RFC 1918
            (a == 192 && b == 168) || // 192.168.0.0/16 RFC 1918
            (a == 169 && b == 254) || // 169.254.0.0/16 link-local
            (a == 100 && b in 64..127) // 100.64.0.0/10 CGNAT / Tailscale
    }
}
