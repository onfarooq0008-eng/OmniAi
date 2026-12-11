package app.omniagent.core.http

import java.net.InetAddress
import java.net.URI

/**
 * SSRF protection for tools that fetch model-chosen URLs. Literal hosts are checked here; the Android transport
 * additionally checks every resolved address with [isPrivateAddress] (DNS can point a public name at a private IP).
 */
object UrlGuard {
    fun requirePublic(url: String) {
        val u = try { URI(url) } catch (_: Exception) { throw NetworkException("Invalid URL") }
        val scheme = u.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") throw NetworkException("Only http and https URLs are allowed")
        if (u.userInfo != null) throw NetworkException("URLs with embedded credentials are not allowed")
        val host = u.host?.lowercase()?.trim('[', ']') ?: throw NetworkException("URL has no host")
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || !host.contains('.') && !host.contains(':'))
            throw NetworkException("Blocked: '$host' is a local or internal address")
        val literal = parseLiteral(host)
        if (literal != null && isPrivateAddress(literal)) throw NetworkException("Blocked: '$host' is a private or reserved address")
    }

    private val V4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /** Only parses IP literals; never performs DNS. */
    private fun parseLiteral(host: String): InetAddress? = when {
        V4.matches(host) -> InetAddress.getByAddress(host.split('.').map { it.toInt().coerceIn(0, 255).toByte() }.toByteArray())
        host.contains(':') -> try { InetAddress.getByName(host) } catch (_: Exception) { null }
        host.all { it.isDigit() } || host.startsWith("0x") -> throw NetworkException("Blocked: numeric host '$host'")
        else -> null
    }

    fun isPrivateAddress(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address
        if (b.size == 4) {
            val x = b[0].toInt() and 0xff; val y = b[1].toInt() and 0xff
            if (x == 100 && y in 64..127) return true      // carrier-grade NAT
            if (x == 169 && y == 254) return true          // link-local / cloud metadata
            if (x == 0 || x >= 240) return true
            if (x == 192 && y == 0 && (b[2].toInt() and 0xff) == 0) return true
        } else if (b.size == 16) {
            if ((b[0].toInt() and 0xfe) == 0xfc) return true // unique local fc00::/7
            // IPv4-mapped ::ffff:a.b.c.d
            if ((0..9).all { b[it].toInt() == 0 } && (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff)
                return isPrivateAddress(InetAddress.getByAddress(b.copyOfRange(12, 16)))
        }
        return false
    }
}
