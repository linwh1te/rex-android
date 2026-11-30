package com.tinycraft.rexandroid.protocol

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Turns what a person types for a host into the base URLs to try, in order.
 * Mirrors how `rex -S HOST` resolves a bare host: HTTPS on 443, then HTTPS on
 * 7297, then HTTP on 7297.
 */
object ServerAddress {
    const val DEFAULT_PORT = 7297

    class Invalid(message: String) : Exception(message)

    fun candidates(input: String): List<HttpUrl> {
        val s = input.trim().removeSuffix("/")
        if (s.isEmpty()) throw Invalid("Enter a host name or address.")
        val lower = s.lowercase()
        when {
            lower.startsWith("ssh://") -> {
                if (SshTarget.parse(s) == null) throw Invalid("Write SSH hosts as ssh://user@host[:port][/socket].")
                return listOf(("http://" + SshTunnel.URL_HOST + "/").toHttpUrlOrNull()!!)
            }
            lower.startsWith("unix://") || lower.startsWith("/") -> throw Invalid("Unix sockets only work on the server's own machine.")
            lower.startsWith("tailnet://") -> return listOfNotNull(("http://" + s.substringAfter("://")).toHttpUrlOrNull())
            lower.startsWith("ws://") -> return listOfNotNull(("http://" + s.substring(5)).toHttpUrlOrNull())
            lower.startsWith("wss://") -> return listOfNotNull(("https://" + s.substring(6)).toHttpUrlOrNull())
            lower.startsWith("http://") || lower.startsWith("https://") ->
                return listOfNotNull(s.toHttpUrlOrNull()).ifEmpty { throw Invalid("That address isn't valid.") }
        }
        // user@host is accepted for login servers: https://user@host
        val hasPort = Regex(":(\\d+)$").containsMatchIn(s) && !s.startsWith("[") || Regex("^\\[.*]:\\d+$").matches(s)
        val out = ArrayList<HttpUrl>()
        if (hasPort) {
            "https://$s".toHttpUrlOrNull()?.let(out::add)
            "http://$s".toHttpUrlOrNull()?.let(out::add)
        } else {
            "https://$s".toHttpUrlOrNull()?.let(out::add)
            "https://$s:$DEFAULT_PORT".toHttpUrlOrNull()?.let(out::add)
            "http://$s:$DEFAULT_PORT".toHttpUrlOrNull()?.let(out::add)
        }
        if (out.isEmpty()) throw Invalid("That address isn't valid.")
        // Plain HTTP first for the conventional plain port, so we don't wait on a TLS failure.
        return out.sortedBy { if (it.port == DEFAULT_PORT && !it.isHttps) 0 else 1 }.let { sorted ->
            if (hasPort && out.first().port == DEFAULT_PORT) sorted else out
        }
    }

    fun ws(base: HttpUrl, path: String): String {
        val scheme = if (base.isHttps) "wss" else "ws"
        val b = base.newBuilder().encodedPath(path).build().toString()
        return scheme + b.substring(b.indexOf(':'))
    }

    fun describe(url: HttpUrl): String {
        val port = if ((url.isHttps && url.port == 443) || (!url.isHttps && url.port == 80)) "" else ":${url.port}"
        return "${url.scheme}://${url.host}$port"
    }
}
