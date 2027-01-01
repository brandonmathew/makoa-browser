package com.makoa.browser.tor

/**
 * Bridge / pluggable-transport selection and bridge-line parsing.
 *
 * Pure Kotlin, no Android dependencies: unit-tested, and safe to run on
 * untrusted pasted text. The parser is the injection boundary between
 * user-pasted bridge lines and the generated torrc — [BridgeLine.torrcLine]
 * is always reconstructed from parsed, validated parts, never from the
 * raw input, so a pasted line cannot smuggle extra torrc directives.
 *
 * Bridge line grammar (torrc `Bridge` value):
 *
 *     [transport] host:port [[ipv6]:port] [fingerprint] [key=value ...]
 *
 * - `transport` is a known pluggable-transport name (see
 *   [BridgeTransport.ptNames]); absent means a plain bridge.
 * - `fingerprint` is 40 hex characters. It is optional: Snowflake lines
 *   in particular are commonly distributed without one, carrying only
 *   `url=` / `fronts=` / `ice=` parameters.
 * - Parameters are `key=value` tokens (obfs4 `cert=` / `iat-mode=`,
 *   Snowflake `url=` / `fronts=` / `ice=`, webtunnel `url=`, ...).
 */
enum class BridgeTransport(val id: String, val label: String) {
    AUTO("auto", "Auto (from bridge lines)"),
    PLAIN("plain", "Plain bridges (no transport)"),
    OBFS4("obfs4", "obfs4"),
    SNOWFLAKE("snowflake", "Snowflake"),
    WEBTUNNEL("webtunnel", "WebTunnel"),
    MEEK_LITE("meek_lite", "meek_lite"),
    DNSTT("dnstt", "DNSTT"),
    ;

    companion object {
        /**
         * Every pluggable-transport name the parser accepts as the first
         * token of a bridge line, normalized to lowercase. Includes legacy
         * transports (obfs2/obfs3/scramblesuit) that are parseable — so a
         * pasted line is understood and reported accurately — even though
         * they are not selectable in the UI and IPtProxy cannot start them.
         */
        val ptNames: Set<String> = setOf(
            "obfs4",
            "snowflake",
            "webtunnel",
            "meek_lite",
            "dnstt",
            "obfs2",
            "obfs3",
            "scramblesuit",
        )

        /** Unknown / null ids fall back to [AUTO]. */
        fun fromId(id: String?): BridgeTransport {
            val normalized = id?.trim()?.lowercase() ?: return AUTO
            return entries.firstOrNull { it.id == normalized } ?: AUTO
        }
    }
}

/**
 * One validated bridge line.
 *
 * @param raw the line as pasted, trimmed (kept for display/debugging;
 *   never written to torrc — use [torrcLine]).
 * @param transport lowercase pluggable-transport name, or null for a
 *   plain bridge.
 * @param address normalized `host:port` or `[ipv6]:port`.
 * @param fingerprint 40 hex characters, normalized to uppercase, or null.
 * @param params `key=value` parameters in paste order.
 */
data class BridgeLine(
    val raw: String,
    val transport: String?,
    val address: String,
    val fingerprint: String?,
    val params: Map<String, String>,
) {
    val isPlain: Boolean get() = transport == null

    /**
     * The normalized single-line torrc directive, rebuilt from the parsed
     * parts. Every part was validated to contain no whitespace, quotes,
     * semicolons, or control characters, so this cannot inject additional
     * torrc directives.
     */
    fun torrcLine(): String = buildString {
        append("Bridge ")
        if (transport != null) append(transport).append(' ')
        append(address)
        if (fingerprint != null) append(' ').append(fingerprint)
        for ((key, value) in params) {
            append(' ').append(key).append('=').append(value)
        }
    }
}

data class BridgeParseResult(
    val lines: List<BridgeLine>,
    val errors: List<String>,
) {
    /**
     * True when no line failed to parse. Note an empty / all-comment
     * input is "valid" with zero [lines]; callers enabling bridges must
     * also require `lines.isNotEmpty()`.
     */
    val isValid: Boolean get() = errors.isEmpty()

    /** Pluggable transports IPtProxy must start for these lines. */
    val transportsNeeded: Set<String>
        get() = lines.mapNotNull { it.transport }.toSet()
}

object BridgeParser {

    private val WHITESPACE = Regex("\\s+")
    private val PARAM_KEY = Regex("[A-Za-z0-9_-]+")
    private val HOST = Regex("[A-Za-z0-9._-]+")
    private val IPV6 = Regex("[0-9A-Fa-f:.]+")
    private val FINGERPRINT = Regex("[0-9A-Fa-f]{40}")

    /** Characters that have no place in a bridge line and could break out
     *  of the torrc `Bridge` directive. Tab is allowed (token separator). */
    private fun hasForbiddenChar(line: String): Boolean = line.any { c ->
        c == '"' || c == '\'' || c == ';' || c == '`' ||
            (c.code < 0x20 && c != '\t') || c.code == 0x7F
    }

    /**
     * Parses pasted bridge text. Blank lines and `#` comments are
     * skipped; an optional leading `Bridge ` keyword is stripped.
     * Duplicate lines (after normalization) are dropped. Errors are
     * collected per line as `"Line N: <reason>"` — the line content is
     * never echoed into an error — and valid lines are still returned.
     */
    fun parse(text: String): BridgeParseResult {
        val lines = mutableListOf<BridgeLine>()
        val seen = mutableSetOf<String>()
        val errors = mutableListOf<String>()

        text.lines().forEachIndexed { index, rawLine ->
            val lineNumber = index + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed

            fun fail(reason: String) {
                errors += "Line $lineNumber: $reason"
            }

            if (hasForbiddenChar(trimmed)) {
                fail("contains a forbidden character (quote, semicolon, backtick, or control character)")
                return@forEachIndexed
            }

            // Strip an optional leading torrc keyword: "Bridge obfs4 ...".
            val body = when {
                trimmed.equals("Bridge", ignoreCase = true) -> ""
                trimmed.length > 7 &&
                    trimmed.substring(0, 6).equals("Bridge", ignoreCase = true) &&
                    trimmed[6].isWhitespace() -> trimmed.substring(7).trim()
                else -> trimmed
            }
            if (body.isEmpty()) {
                fail("missing bridge address")
                return@forEachIndexed
            }

            val tokens = body.split(WHITESPACE)
            var pos = 0

            val transport = tokens[0].lowercase()
                .takeIf { it in BridgeTransport.ptNames }
                ?.also { pos = 1 }

            if (pos >= tokens.size) {
                fail("missing bridge address")
                return@forEachIndexed
            }
            val address = normalizeAddress(tokens[pos])
            if (address == null) {
                fail("invalid address (expected host:port or [ipv6]:port, port 1-65535)")
                return@forEachIndexed
            }
            pos++

            var fingerprint: String? = null
            val params = linkedMapOf<String, String>()
            var failed = false
            while (pos < tokens.size && !failed) {
                val token = tokens[pos]
                val eq = token.indexOf('=')
                when {
                    eq > 0 -> {
                        val key = token.substring(0, eq)
                        val value = token.substring(eq + 1)
                        when {
                            !PARAM_KEY.matches(key) ->
                                fail("invalid parameter name").also { failed = true }
                            value.isEmpty() ->
                                fail("parameter '$key' has an empty value").also { failed = true }
                            // Value charset is already constrained by the
                            // forbidden-character check and whitespace split.
                            else -> params[key] = value // duplicate keys: last wins
                        }
                    }
                    fingerprint == null && params.isEmpty() && FINGERPRINT.matches(token) ->
                        fingerprint = token.uppercase()
                    fingerprint == null && params.isEmpty() ->
                        fail("expected a 40-character hex fingerprint or key=value parameter")
                            .also { failed = true }
                    else ->
                        fail("unexpected token (expected key=value parameter)")
                            .also { failed = true }
                }
                pos++
            }
            if (failed) return@forEachIndexed

            val line = BridgeLine(
                raw = trimmed,
                transport = transport,
                address = address,
                fingerprint = fingerprint,
                params = params,
            )
            // Dedupe on the normalized form so "Bridge obfs4 ..." and
            // "obfs4 ..." (or fingerprint case differences) collapse.
            if (seen.add(line.torrcLine())) lines += line
        }

        return BridgeParseResult(lines = lines, errors = errors)
    }

    /**
     * Checks the user's transport selection against the parsed lines.
     * Returns mismatch errors, empty when the selection fits:
     * - [BridgeTransport.AUTO] always fits (transports come from lines).
     * - [BridgeTransport.PLAIN] requires every line to be plain.
     * - A specific transport requires every line to use that transport.
     */
    fun validateSelection(
        selection: BridgeTransport,
        result: BridgeParseResult,
    ): List<String> {
        if (selection == BridgeTransport.AUTO || result.lines.isEmpty()) {
            return emptyList()
        }
        return if (selection == BridgeTransport.PLAIN) {
            val withTransport = result.lines.filter { !it.isPlain }
            if (withTransport.isEmpty()) {
                emptyList()
            } else {
                val found = withTransport.mapNotNull { it.transport }.toSortedSet()
                listOf(
                    "Plain bridges selected, but ${withTransport.size} line(s) use a " +
                        "pluggable transport (${found.joinToString(", ")}). " +
                        "Choose Auto or the matching transport.",
                )
            }
        } else {
            val mismatched = result.lines.filter { it.transport != selection.id }
            if (mismatched.isEmpty()) {
                emptyList()
            } else {
                val plainCount = mismatched.count { it.isPlain }
                val otherTransports = mismatched.mapNotNull { it.transport }.toSortedSet()
                val found = buildList {
                    if (plainCount > 0) add("$plainCount plain")
                    if (otherTransports.isNotEmpty()) {
                        add(otherTransports.joinToString(", "))
                    }
                }.joinToString("; ")
                listOf(
                    "${selection.label} selected, but ${mismatched.size} line(s) do not " +
                        "use it ($found). Choose Auto or paste only ${selection.label} lines.",
                )
            }
        }
    }

    /** Returns the normalized address, or null if [token] is not a valid
     *  `host:port` / `[ipv6]:port`. */
    private fun normalizeAddress(token: String): String? {
        if (token.startsWith("[")) {
            val close = token.indexOf(']')
            if (close < 0 || close + 1 >= token.length || token[close + 1] != ':') {
                return null
            }
            val host = token.substring(1, close)
            // Must actually look like IPv6 (contains a colon), not [hostname].
            if (!host.contains(':') || !IPV6.matches(host)) return null
            val port = parsePort(token.substring(close + 2)) ?: return null
            return "[${host.lowercase()}]:$port"
        }
        val colon = token.lastIndexOf(':')
        if (colon <= 0) return null
        val host = token.substring(0, colon)
        // A second colon means a bare (unbracketed) IPv6 address: reject,
        // torrc requires the bracketed form.
        if (host.contains(':') || !HOST.matches(host)) return null
        val port = parsePort(token.substring(colon + 1)) ?: return null
        return "$host:$port"
    }

    private fun parsePort(text: String): Int? {
        if (text.isEmpty() || !text.all { it.isDigit() }) return null
        val port = text.toIntOrNull() ?: return null
        return port.takeIf { it in 1..65535 }
    }
}
