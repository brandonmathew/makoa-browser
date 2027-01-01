package com.makoa.browser.crash

/**
 * Redaction layer for every log line that reaches disk.
 *
 * Hard rule from the spec: log files must never become a browsing
 * record. URLs, onion addresses, hostnames in URL position, query
 * strings, and long opaque tokens are stripped before writing.
 * Stack-trace class/method/file/line detail is preserved because
 * that is what makes a crash report useful.
 */
object Redactor {

    private val urlRegex = Regex("""(?i)\b[a-z][a-z0-9+.-]*://[^\s"'<>)\]]+""")
    private val onionRegex = Regex("""(?i)\b[a-z2-7]{16,}\.onion\b[^\s"'<>)\]]*""")
    private val wwwRegex = Regex("""(?i)\bwww\.[^\s"'<>)\]]+""")
    private val emailRegex = Regex("""(?i)\b[^\s@]+@[^\s@]+\.[^\s@]+\b""")
    // Long base64/hex-looking tokens (cookies, auth material, keys).
    private val tokenRegex = Regex("""(?<![A-Za-z0-9+/_-])[A-Za-z0-9+/_-]{40,}={0,2}\b""")
    // Bare host/path and IP:port/path without a scheme (Phase 5).
    private val bareHostPathRegex = Regex(
        """(?i)\b(?:[a-z0-9-]+\.)+(?:com|net|org|io|onion|info|xyz|site|top|dev|app|me|co|uk|de|ru|cn)(?::\d+)?/[^\s"'<>)\]]*""",
    )
    private val ipPortRegex = Regex(
        """\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?:/[^\s"'<>)\]]*)?""",
    )
    // user:pass@host credentials without a scheme.
    private val credentialRegex = Regex(
        """(?i)\b[^\s:@/]+:[^\s@/]+@[^\s/]+""",
    )
    // Bridge-line shape: transport + address + fingerprint/cert.
    private val bridgeLineRegex = Regex(
        """(?i)\b(?:obfs4|snowflake|webtunnel|meek_lite|dnstt)\s+\S+.*""",
    )

    fun redact(text: String): String {
        var out = text
        out = urlRegex.replace(out, "[url]")
        out = onionRegex.replace(out, "[onion]")
        out = wwwRegex.replace(out, "[url]")
        out = bridgeLineRegex.replace(out, "[bridge line]")
        out = credentialRegex.replace(out, "[credentials]")
        out = bareHostPathRegex.replace(out, "[url]")
        out = ipPortRegex.replace(out, "[address]")
        out = emailRegex.replace(out, "[email]")
        out = tokenRegex.replace(out) { match ->
            // Keep fully-qualified class names readable: they contain
            // dots, which the token regex already excludes, so anything
            // reaching here is an opaque token.
            "[token:${match.value.length}]"
        }
        return out
    }
}
