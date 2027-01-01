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

    fun redact(text: String): String {
        var out = text
        out = urlRegex.replace(out, "[url]")
        out = onionRegex.replace(out, "[onion]")
        out = wwwRegex.replace(out, "[url]")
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
