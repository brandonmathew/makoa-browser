package com.makoa.browser.settings

import com.makoa.browser.search.SearchEngine

/**
 * Tor-style security levels. Enforcement is layered (see
 * docs/HARDENING.md for parity gaps):
 *  - Gecko prefs per level ([com.makoa.browser.gecko.GeckoPrefs])
 *  - Per-session `allowJavascript` for direct loads
 *  - Built-in extension script-request blocking + media tap-to-play
 *    for subresource/inline-adjacent cases GeckoView cannot gate
 *    per-site natively. Inline scripts on a page loaded at Safer
 *    over HTTP clearnet are the known gap: the extension can block
 *    script *requests*, not inline blocks, and GeckoView has no
 *    NoScript-equivalent per-site JS API.
 */
enum class SecurityLevel(val id: String, val label: String, val summary: String) {
    STANDARD(
        "standard",
        "Standard",
        "All browser and website features enabled. Required for " +
            "userscripts and the scraper on their sites.",
    ),
    SAFER(
        "safer",
        "Safer",
        "JavaScript disabled on non-HTTPS clearnet sites, some " +
            "fonts and math symbols disabled, audio/video tap-to-play. " +
            "Some sites lose functionality.",
    ),
    SAFEST(
        "safest",
        "Safest",
        "JavaScript disabled on all sites, stricter fonts/icons, " +
            "audio/video tap-to-play. Only static sites and basic " +
            "services work fully.",
    ),
    ;

    /** Whether page JavaScript may run for [url] at this level. */
    fun javascriptAllowed(url: String): Boolean = when (this) {
        STANDARD -> true
        SAFEST -> url.startsWith("about:")
        SAFER -> url.startsWith("about:") ||
            url.startsWith("https://", ignoreCase = true) ||
            SearchEngine.isOnion(url)
    }

    /** HTML5 media requires a tap at Safer/Safest (Tor parity). */
    val mediaTapToPlay: Boolean get() = this != STANDARD

    /** Downloadable fonts / MathML / SVG restrictions per level. */
    val downloadableFonts: Boolean get() = this == STANDARD
    val mathMlDisabled: Boolean get() = this != STANDARD
    val svgDisabled: Boolean get() = this == SAFEST

    companion object {
        fun fromId(id: String?): SecurityLevel =
            entries.firstOrNull { it.id == id } ?: STANDARD
    }
}
