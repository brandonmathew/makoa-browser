package com.makoa.browser.tor

/** Tor lifecycle as the UI and the fail-closed gate see it. */
sealed interface TorState {
    data object Off : TorState
    data class Starting(val bootstrapPercent: Int = 0, val summary: String = "") : TorState
    data class On(val socksPort: Int) : TorState
    data object Stopping : TorState
    data class Error(val message: String) : TorState

    /**
     * Browsing/downloads are allowed only in [On] on the pinned
     * SOCKS port. Every consumer hardcodes TorConfig.SOCKS_PORT;
     * if tor-android ever reports a different port, ready must
     * stay false rather than silently using whatever foreign
     * SOCKS listener sits on 9150 (Phase 5 audit).
     */
    val isReady: Boolean
        get() = this is On && socksPort == TorConfig.SOCKS_PORT
}

/** Outcome of one New Identity request, for UI + diagnostics. */
data class IdentityResult(
    val success: Boolean,
    val message: String,
    val atMs: Long = System.currentTimeMillis(),
    /** True when Tor had to be restarted to get fresh circuits. */
    val viaRestart: Boolean = false,
)

/** Parses Tor control-port `status/bootstrap-phase` replies. */
object BootstrapParser {

    private val progressRegex = Regex("""PROGRESS=(\d{1,3})""")
    private val summaryRegex = Regex("""SUMMARY="([^"]*)"""")

    data class Bootstrap(val percent: Int, val summary: String)

    fun parse(statusBootstrapPhase: String?): Bootstrap? {
        if (statusBootstrapPhase.isNullOrBlank()) return null
        val percent = progressRegex.find(statusBootstrapPhase)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?.coerceIn(0, 100)
            ?: return null
        val summary = summaryRegex.find(statusBootstrapPhase)
            ?.groupValues?.get(1)
            .orEmpty()
        return Bootstrap(percent, summary)
    }
}
