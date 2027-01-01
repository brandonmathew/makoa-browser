package com.makoa.browser.search

import java.net.URLEncoder

/**
 * Address-bar interpretation: URL vs DuckDuckGo search.
 * No search suggestions ever (they leak keystrokes), and searches
 * only happen on submit, over Tor like everything else.
 */
object SearchEngine {

    private const val DDG_SEARCH = "https://duckduckgo.com/?q="
    private val schemeRegex = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")
    private val hostLikeRegex = Regex(
        """^(localhost|[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+)(:\d+)?([/?#].*)?$""",
    )

    /** Returns the URL to load for raw address-bar [input]. */
    fun resolve(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return "about:blank"
        if (schemeRegex.containsMatchIn(trimmed)) return trimmed
        if (trimmed.startsWith("about:")) return trimmed
        if (hostLikeRegex.matches(trimmed)) {
            // .onion services are HTTP by default; clearnet hosts get
            // HTTPS (Gecko HTTPS-only mode is the backstop).
            val host = trimmed.substringBefore('/').substringBefore(':')
            val scheme = if (host.endsWith(".onion", ignoreCase = true)) "http" else "https"
            return "$scheme://$trimmed"
        }
        return DDG_SEARCH + URLEncoder.encode(trimmed, Charsets.UTF_8.name())
    }

    fun isOnion(url: String): Boolean {
        val host = url.substringAfter("://", "")
            .substringBefore('/').substringBefore(':')
        return host.endsWith(".onion", ignoreCase = true)
    }
}
