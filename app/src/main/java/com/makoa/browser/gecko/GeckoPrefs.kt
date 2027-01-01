package com.makoa.browser.gecko

import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tor.TorConfig

/**
 * Proxy + hardening preferences for Gecko.
 *
 * GeckoView has no public proxy API. Two mechanisms are combined
 * and verified, because neither alone is a documented production
 * contract:
 * 1. `geckoview-config.yaml` via GeckoRuntimeSettings.configFilePath
 *    before runtime creation, so prefs apply before any load.
 * 2. GeckoPreferenceController (experimental in 162) re-asserts
 *    prefs and reads critical ones back; mismatch blocks browsing
 *    (fail closed). Security-level prefs re-assert on level change.
 *
 * Whether every pref exists/takes effect in GeckoView 162 is a
 * device-verification item (docs/HARDENING.md), not an assumption.
 */
object GeckoPrefs {

    /** Tor Browser reports Android 10 for all Android devices. */
    const val STANDARD_UA =
        "Mozilla/5.0 (Android 10; Mobile; rv:162.0) Gecko/162.0 Firefox/162.0"

    fun prefs(
        socksPort: Int = TorConfig.SOCKS_PORT,
        level: SecurityLevel = SecurityLevel.STANDARD,
    ): Map<String, Any> = linkedMapOf(
        // Tor SOCKS proxy: everything through Tor, DNS remote.
        "network.proxy.type" to 1,
        "network.proxy.socks" to TorConfig.SOCKS_HOST,
        "network.proxy.socks_port" to socksPort,
        "network.proxy.socks_version" to 5,
        "network.proxy.socks_remote_dns" to true,
        "network.proxy.socks5_remote_dns" to true,
        "network.proxy.no_proxies_on" to "",
        "network.proxy.allow_hijacking_localhost" to false,
        "network.trr.mode" to 5,
        "network.dns.disablePrefetch" to true,
        "network.prefetch-next" to false,
        "network.predictor.enabled" to false,
        "network.http.speculative-parallel-limit" to 0,
        "network.captive-portal-service.enabled" to false,
        "network.connectivity-service.enabled" to false,
        // Fingerprinting resistance.
        "privacy.resistFingerprinting" to true,
        "privacy.resistFingerprinting.letterboxing" to true,
        "privacy.resistFingerprinting.block_mozAddonManager" to true,
        "privacy.resistFingerprinting.randomDataOnCanvasExtract" to true,
        "privacy.spoof_english" to 2,
        "general.useragent.override" to STANDARD_UA,
        "intl.accept_languages" to "en-US, en",
        "network.IDN_show_punycode" to true,
        // Isolation: first-party / total cookie protection.
        "privacy.firstparty.isolate" to true,
        "network.cookie.cookieBehavior" to 5,
        "network.cookie.cookieBehavior.pbmode" to 5,
        "privacy.partition.network_state" to true,
        "privacy.partition.serviceWorkers" to true,
        "privacy.trackingprotection.enabled" to true,
        "privacy.trackingprotection.pbmode.enabled" to true,
        "privacy.trackingprotection.fingerprinting.enabled" to true,
        "privacy.trackingprotection.cryptomining.enabled" to true,
        "privacy.trackingprotection.socialtracking.enabled" to true,
        "privacy.query_stripping.enabled" to true,
        "privacy.query_stripping.enabled.pbmode" to true,
        // Referrer / cache / session hygiene (no history).
        "network.http.referer.trimmingPolicy" to 2,
        "network.http.referer.XOriginPolicy" to 2,
        "network.http.referer.spoofSource" to false,
        "browser.privatebrowsing.autostart" to true,
        "browser.cache.disk.enable" to false,
        "browser.cache.offline.enable" to false,
        "privacy.clearOnShutdown.cookies" to true,
        "privacy.clearOnShutdown.cache" to true,
        "privacy.clearOnShutdown.history" to true,
        "privacy.clearOnShutdown.sessions" to true,
        "privacy.clearOnShutdown.siteSettings" to true,
        "browser.search.suggest.enabled" to false,
        "browser.urlbar.suggest.searches" to false,
        "browser.formfill.enable" to false,
        "signon.rememberSignons" to false,
        // Leak / sensor surface off by default.
        "media.peerconnection.enabled" to false,
        "media.navigator.enabled" to false,
        "geo.enabled" to false,
        "dom.battery.enabled" to false,
        "device.sensors.enabled" to false,
        "dom.vibrator.enabled" to false,
        "dom.webnotifications.enabled" to false,
        "dom.push.enabled" to false,
        "dom.serviceWorkers.enabled" to false,
        "permissions.default.geo" to 2,
        "permissions.default.camera" to 2,
        "permissions.default.microphone" to 2,
        "permissions.default.desktop-notification" to 2,
        "permissions.default.xr" to 2,
        "media.eme.enabled" to false,
        "media.gmp-provider.enabled" to false,
        "browser.safebrowsing.malware.enabled" to false,
        "browser.safebrowsing.phishing.enabled" to false,
        "browser.safebrowsing.downloads.enabled" to false,
        // Telemetry / discovery / experiments off.
        "toolkit.telemetry.enabled" to false,
        "datareporting.healthreport.uploadEnabled" to false,
        "datareporting.policy.dataSubmissionEnabled" to false,
        "app.shield.optoutstudies.enabled" to false,
        "browser.discovery.enabled" to false,
        "browser.newtabpage.activity-stream.feeds.telemetry" to false,
        "browser.newtabpage.activity-stream.telemetry" to false,
        // HTTPS-only clearnet, onions secure.
        "dom.security.https_only_mode" to true,
        "dom.security.https_only_mode.upgrade_onion" to false,
        "dom.securecontext.allowlist_onions" to true,
        // Security-level dependent.
        "media.autoplay.default" to if (level.mediaTapToPlay) 5 else 1,
        "gfx.downloadable_fonts.enabled" to level.downloadableFonts,
        "mathml.disabled" to level.mathMlDisabled,
        "svg.disabled" to level.svgDisabled,
        "webgl.disabled" to (level != SecurityLevel.STANDARD),
    )

    /** Must read back exactly or browsing stays blocked. */
    val criticalProxyPrefs: List<String> = listOf(
        "network.proxy.type",
        "network.proxy.socks",
        "network.proxy.socks_port",
        "network.proxy.socks_version",
        "network.proxy.socks_remote_dns",
        "network.proxy.socks5_remote_dns",
        "network.proxy.no_proxies_on",
        "network.proxy.allow_hijacking_localhost",
        "network.trr.mode",
        "network.dns.disablePrefetch",
        "network.captive-portal-service.enabled",
        "media.peerconnection.enabled",
        "media.navigator.enabled",
        "geo.enabled",
    )

    /** Re-asserted when the security level changes. */
    val securityLevelPrefs: List<String> = listOf(
        "media.autoplay.default",
        "gfx.downloadable_fonts.enabled",
        "mathml.disabled",
        "svg.disabled",
        "webgl.disabled",
    )

    fun renderConfigYaml(prefs: Map<String, Any> = prefs()): String {
        val sb = StringBuilder()
        sb.appendLine("# Generated by Makoa Browser. Do not edit.")
        sb.appendLine("prefs:")
        for ((key, value) in prefs) {
            val rendered = when (value) {
                is String -> "\"${value.replace("\"", "\\\"")}\""
                is Boolean, is Int -> value.toString()
                else -> throw IllegalArgumentException("Unsupported pref type for $key")
            }
            sb.appendLine("  $key: $rendered")
        }
        return sb.toString()
    }
}
