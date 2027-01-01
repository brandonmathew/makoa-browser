package com.makoa.browser.userscripts

import java.net.URI
import java.security.MessageDigest

/**
 * Userscript metadata, match patterns, grants and install-review
 * models. Pure Kotlin (no Android/Gecko) so the whole surface is
 * unit-tested on the JVM.
 *
 * Semantics follow Tampermonkey where Gecko allows; deviations are
 * documented in docs/PHASE4.md, not hidden. Scripts run with full
 * power by Brandon's decision ("scripts win" over anonymity), but
 * native-power APIs are still permission-gated per script and every
 * GM call is authenticated (see [GmCallAuthenticator]).
 */

enum class RunAt(val id: String, val label: String) {
    DOCUMENT_START("document-start", "Document start"),
    DOCUMENT_END("document-end", "Document end"),
    DOCUMENT_IDLE("document-idle", "Document idle"),
    ;

    companion object {
        fun fromId(id: String?): RunAt =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() }
                ?: DOCUMENT_IDLE
    }
}

/** Native-power permissions beyond ordinary Tampermonkey grants. */
enum class ScriptPermission(val id: String, val label: String, val detail: String) {
    SAVE_TO_FOLDER(
        "save-to-folder",
        "Save files to your download folder",
        "GM_download writes into the folder you chose for downloads.",
    ),
    NEW_IDENTITY(
        "new-identity",
        "Start a new Tor identity",
        "Clears site data and tabs, then requests fresh Tor circuits.",
    ),
    MEDIA_LIST(
        "media-list",
        "See detected media on the page",
        "Reads the media sniffer's list for the current tab.",
    ),
    NOTIFICATIONS(
        "notifications",
        "Show Android notifications",
        "GM_notification posts a system notification.",
    ),
    ;

    companion object {
        fun fromId(id: String?): ScriptPermission? =
            entries.firstOrNull { it.id == id }
    }
}

/** Grant names a script may declare. Unknown grants are surfaced. */
object GmGrants {
    val KNOWN: Set<String> = setOf(
        "none",
        "GM_setValue", "GM_getValue", "GM_deleteValue", "GM_listValues",
        "GM_addValueChangeListener", "GM_removeValueChangeListener",
        "GM_xmlhttpRequest", "GM_download", "GM_openInTab",
        "GM_addStyle", "GM_notification", "GM_setClipboard",
        "GM_log", "GM_info", "GM_registerMenuCommand",
        "GM_unregisterMenuCommand", "GM_getResourceText",
        "GM_getResourceURL", "GM_cookie", "unsafeWindow",
        // Makoa native-power extras (permission-gated).
        "Makoa_newIdentity", "Makoa_getDetectedMedia",
        // Common aliases Tampermonkey scripts also use.
        "GM.setValue", "GM.getValue", "GM.deleteValue", "GM.listValues",
        "GM.xmlHttpRequest", "GM.download", "GM.openInTab",
        "GM.addStyle", "GM.notification", "GM.setClipboard",
        "GM.log", "GM.info", "GM.registerMenuCommand",
        "GM.getResourceText", "GM.getResourceUrl",
    )

    /** Permission a grant needs, if any. */
    fun permissionFor(grant: String): ScriptPermission? = when (grant) {
        "GM_download", "GM.download" -> ScriptPermission.SAVE_TO_FOLDER
        "GM_notification", "GM.notification" ->
            ScriptPermission.NOTIFICATIONS
        "Makoa_newIdentity" -> ScriptPermission.NEW_IDENTITY
        "Makoa_getDetectedMedia" -> ScriptPermission.MEDIA_LIST
        else -> null
    }
}

data class ScriptResource(
    val name: String,
    val url: String,
)

data class UserscriptMetadata(
    val name: String = "",
    val namespace: String = "",
    val version: String = "1.0",
    val description: String = "",
    val author: String = "",
    val iconUrl: String = "",
    val matches: List<String> = emptyList(),
    val includes: List<String> = emptyList(),
    val excludes: List<String> = emptyList(),
    val excludeMatches: List<String> = emptyList(),
    val runAt: RunAt = RunAt.DOCUMENT_IDLE,
    val grants: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val resources: List<ScriptResource> = emptyList(),
    val connects: List<String> = emptyList(),
    val updateUrl: String = "",
    val downloadUrl: String = "",
    val homepageUrl: String = "",
    val noFrames: Boolean = false,
    /** Metadata keys we do not understand, kept for review UI. */
    val unknownKeys: List<String> = emptyList(),
) {
    /** Tampermonkey identity: namespace + name. */
    val identityKey: String
        get() = (namespace.ifBlank { "makoa.local" }) + "::" + name

    val grantNone: Boolean
        get() = grants.any { it == "none" }

    val requestedPermissions: Set<ScriptPermission>
        get() = grants.mapNotNull { GmGrants.permissionFor(it) }.toSet()

    val unknownGrants: List<String>
        get() = grants.filter { it !in GmGrants.KNOWN }

    fun hasGrant(vararg names: String): Boolean =
        grants.any { it in names }

    /** Display summary of where the script runs. */
    val matchSummary: String
        get() = when {
            matches.isNotEmpty() -> matches.joinToString(", ")
            includes.isNotEmpty() -> includes.joinToString(", ")
            else -> "No match pattern"
        }
}

data class MetadataError(val line: Int, val message: String)

data class MetadataParseResult(
    val metadata: UserscriptMetadata?,
    val errors: List<MetadataError>,
    /** 1-based line where the metadata block ends, 0 if none. */
    val blockEndLine: Int = 0,
) {
    val isValid: Boolean get() = metadata != null && errors.isEmpty()
}

object UserscriptMetadataParser {

    const val MAX_SOURCE_BYTES = 2 * 1024 * 1024
    const val MAX_REQUIRE_BYTES = 2 * 1024 * 1024
    const val MAX_REQUIRES_TOTAL_BYTES = 8 * 1024 * 1024
    const val MAX_VALUE_BYTES = 1024 * 1024

    private val startRegex =
        Regex("""^\s*//\s*==UserScript==\s*$""")
    private val endRegex =
        Regex("""^\s*//\s*==/UserScript==\s*$""")
    private val entryRegex =
        Regex("""^\s*//\s*@([\w:.-]+)\s*(.*?)\s*$""")

    /**
     * Parses the ==UserScript== block. Errors carry 1-based line
     * numbers for the editor. A missing block is an error, never a
     * silently-guessed script.
     */
    fun parse(source: String): MetadataParseResult {
        val errors = mutableListOf<MetadataError>()
        if (source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) {
            errors += MetadataError(
                1,
                "Script is larger than ${MAX_SOURCE_BYTES / 1024} KB",
            )
            return MetadataParseResult(null, errors)
        }
        val lines = source.lines()
        var startLine = -1
        var endLine = -1
        for ((index, line) in lines.withIndex()) {
            if (startLine < 0 && startRegex.matches(line)) {
                startLine = index
            } else if (startLine >= 0 && endRegex.matches(line)) {
                endLine = index
                break
            }
        }
        if (startLine < 0) {
            return MetadataParseResult(
                null,
                listOf(
                    MetadataError(
                        1,
                        "Missing // ==UserScript== metadata block",
                    ),
                ),
            )
        }
        if (endLine < 0) {
            return MetadataParseResult(
                null,
                listOf(
                    MetadataError(
                        startLine + 1,
                        "Metadata block is not closed with " +
                            "// ==/UserScript==",
                    ),
                ),
            )
        }

        var name = ""
        var namespace = ""
        var version = "1.0"
        var description = ""
        var author = ""
        var icon = ""
        var runAt = RunAt.DOCUMENT_IDLE
        var updateUrl = ""
        var downloadUrl = ""
        var homepage = ""
        var noFrames = false
        val matches = mutableListOf<String>()
        val includes = mutableListOf<String>()
        val excludes = mutableListOf<String>()
        val excludeMatches = mutableListOf<String>()
        val grants = mutableListOf<String>()
        val requires = mutableListOf<String>()
        val resources = mutableListOf<ScriptResource>()
        val connects = mutableListOf<String>()
        val unknownKeys = mutableListOf<String>()
        val nameLines = mutableMapOf<String, Int>()

        fun noteLine(key: String, line: Int) {
            nameLines.putIfAbsent(key, line)
        }

        for (index in (startLine + 1) until endLine) {
            val line = lines[index]
            val lineNo = index + 1
            if (line.isBlank()) continue
            val entry = entryRegex.matchEntire(line)
            if (entry == null) {
                if (line.trim().startsWith("//")) continue
                errors += MetadataError(
                    lineNo,
                    "Expected a // @key value line inside the " +
                        "metadata block",
                )
                continue
            }
            val key = entry.groupValues[1].lowercase()
            val value = entry.groupValues[2].trim()
            noteLine(key, lineNo)
            when (key) {
                "name" -> name = value
                "namespace" -> namespace = value
                "version" -> version = value.ifBlank { "1.0" }
                "description" -> description = value
                "author" -> author = value
                "icon", "iconurl", "defaulticon" -> icon = value
                "match" -> matches += value
                "include" -> includes += value
                "exclude" -> excludes += value
                "exclude-match" -> excludeMatches += value
                "grant" -> grants += value.split(Regex("\\s+"))
                    .filter { it.isNotEmpty() }
                "require" -> requires += value
                "resource" -> {
                    val parts = value.split(Regex("\\s+"), limit = 2)
                    if (parts.size == 2) {
                        resources += ScriptResource(parts[0], parts[1])
                    } else {
                        errors += MetadataError(
                            lineNo,
                            "@resource needs a name and a URL",
                        )
                    }
                }
                "connect" -> connects += value
                "updateurl" -> updateUrl = value
                "downloadurl" -> downloadUrl = value
                "homepage", "homepageurl", "website", "source" ->
                    homepage = value
                "run-at" -> {
                    val parsed = RunAt.entries.firstOrNull {
                        it.id == value.lowercase()
                    }
                    if (parsed == null) {
                        errors += MetadataError(
                            lineNo,
                            "@run-at must be document-start, " +
                                "document-end or document-idle",
                        )
                    } else {
                        runAt = parsed
                    }
                }
                "noframes" -> noFrames = true
                // Known Tampermonkey keys we accept and ignore or
                // store for review; not errors.
                "license", "copyright", "supporturl", "antifeature",
                "compatible", "incompatible", "tag", "run-in",
                "inject-into", "sandbox", "unwrap", "nocompat",
                "icon64", "icon64url", "update", "download",
                "name:en", "description:en",
                -> Unit
                else -> {
                    if (key.startsWith("name:") ||
                        key.startsWith("description:")
                    ) {
                        // Localized name/description: accepted.
                    } else {
                        unknownKeys += key
                    }
                }
            }
        }

        if (name.isBlank()) {
            errors += MetadataError(
                startLine + 1,
                "@name is required",
            )
        }
        if (matches.isEmpty() && includes.isEmpty()) {
            errors += MetadataError(
                startLine + 1,
                "At least one @match or @include is required",
            )
        }
        matches.forEach { pattern ->
            MatchPattern.parse(pattern).onFailure { error ->
                errors += MetadataError(
                    nameLines["match"] ?: (startLine + 1),
                    "Invalid @match \"$pattern\": ${error.message}",
                )
            }
        }
        excludeMatches.forEach { pattern ->
            MatchPattern.parse(pattern).onFailure { error ->
                errors += MetadataError(
                    nameLines["exclude-match"] ?: (startLine + 1),
                    "Invalid @exclude-match \"$pattern\": " +
                        error.message,
                )
            }
        }
        (requires + resources.map { it.url }).forEach { url ->
            if (!isHttpUrl(url)) {
                errors += MetadataError(
                    nameLines["require"] ?: (startLine + 1),
                    "@require/@resource must be an http(s) URL: $url",
                )
            }
        }
        listOf(updateUrl, downloadUrl).filter { it.isNotEmpty() }
            .forEach { url ->
                if (!isHttpUrl(url)) {
                    errors += MetadataError(
                        nameLines["updateurl"] ?: (startLine + 1),
                        "Update/download URL must be http(s): $url",
                    )
                }
            }
        if (grants.any { it == "none" } && grants.size > 1) {
            errors += MetadataError(
                nameLines["grant"] ?: (startLine + 1),
                "@grant none cannot be combined with other grants",
            )
        }

        val metadata = UserscriptMetadata(
            name = name,
            namespace = namespace,
            version = version,
            description = description,
            author = author,
            iconUrl = icon,
            matches = matches,
            includes = includes,
            excludes = excludes,
            excludeMatches = excludeMatches,
            runAt = runAt,
            grants = grants,
            requires = requires,
            resources = resources,
            connects = connects,
            updateUrl = updateUrl,
            downloadUrl = downloadUrl,
            homepageUrl = homepage,
            noFrames = noFrames,
            unknownKeys = unknownKeys.distinct(),
        )
        return MetadataParseResult(
            metadata = if (errors.isEmpty()) metadata else metadata,
            errors = errors,
            blockEndLine = endLine + 1,
        )
    }

    fun isHttpUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") &&
            !uri.host.isNullOrBlank()
    }
}

/**
 * Chrome/Tampermonkey match pattern: `<scheme>://<host>/<path>`.
 * Scheme `*` means http+https; `*.example.com` matches the host
 * and subdomains; path is a glob. `.onion` hosts work like any
 * other host. Only http/https URLs ever match — about:, data:,
 * blob:, moz-extension: and friends never get userscripts.
 */
data class MatchPattern(
    val raw: String,
    val scheme: String,
    val host: String,
    val pathGlob: String,
) {
    fun matches(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val urlScheme = uri.scheme?.lowercase() ?: return false
        if (urlScheme != "http" && urlScheme != "https") return false
        if (scheme != "*" && scheme != urlScheme) return false
        val urlHost = uri.host?.lowercase() ?: return false
        if (!hostMatches(host, urlHost)) return false
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?').append(uri.rawQuery)
            }
        }
        return globMatches(pathGlob, path)
    }

    /** Regex equivalent for the bridge extension's policy checks. */
    fun toRegexString(): String {
        val schemePart = if (scheme == "*") "https?" else Regex.escape(scheme)
        val hostPart = when {
            host == "*" -> "[^/]+"
            host.startsWith("*.") -> {
                val base = Regex.escape(host.removePrefix("*."))
                "(?:[^/]+\\.)?$base"
            }
            else -> Regex.escape(host)
        }
        val pathPart = globToRegex(pathGlob)
        return "^$schemePart://$hostPart(?::\\d+)?$pathPart$"
    }

    companion object {
        fun parse(raw: String): Result<MatchPattern> {
            val trimmed = raw.trim()
            if (trimmed == "<all_urls>") {
                return Result.success(
                    MatchPattern(trimmed, "*", "*", "/*"),
                )
            }
            val schemeSep = trimmed.indexOf("://")
            if (schemeSep <= 0) {
                return Result.failure(
                    IllegalArgumentException("missing scheme://"),
                )
            }
            val scheme = trimmed.substring(0, schemeSep).lowercase()
            if (scheme !in setOf("*", "http", "https")) {
                return Result.failure(
                    IllegalArgumentException(
                        "scheme must be *, http or https",
                    ),
                )
            }
            val rest = trimmed.substring(schemeSep + 3)
            val pathStart = rest.indexOf('/')
            if (pathStart < 0) {
                return Result.failure(
                    IllegalArgumentException("missing /path"),
                )
            }
            var host = rest.substring(0, pathStart).lowercase()
            val path = rest.substring(pathStart)
            // Optional :port in the pattern is accepted and ignored
            // (match patterns do not gate on port in Tampermonkey).
            val portColon = host.lastIndexOf(':')
            if (portColon > 0 &&
                host.substring(portColon + 1).all { it.isDigit() }
            ) {
                host = host.substring(0, portColon)
            }
            if (host.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("missing host"),
                )
            }
            if (host.contains('*') &&
                host != "*" && !host.startsWith("*.")
            ) {
                return Result.failure(
                    IllegalArgumentException(
                        "host wildcard must be * or *.domain",
                    ),
                )
            }
            if (host.startsWith("*.") && host.length <= 2) {
                return Result.failure(
                    IllegalArgumentException("missing domain after *."),
                )
            }
            return Result.success(MatchPattern(trimmed, scheme, host, path))
        }

        fun hostMatches(patternHost: String, urlHost: String): Boolean =
            when {
                patternHost == "*" -> true
                patternHost.startsWith("*.") -> {
                    val base = patternHost.removePrefix("*.")
                    urlHost == base || urlHost.endsWith(".$base")
                }
                else -> patternHost == urlHost
            }

        fun globMatches(glob: String, value: String): Boolean =
            Regex("^" + globToRegex(glob) + "$").matches(value)

        fun globToRegex(glob: String): String {
            val sb = StringBuilder()
            for (char in glob) {
                when (char) {
                    '*' -> sb.append(".*")
                    '?' -> sb.append('.')
                    else -> sb.append(Regex.escape(char.toString()))
                }
            }
            return sb.toString()
        }
    }
}

/** Whether a script runs on [url]: match/include minus excludes. */
object ScriptMatcher {

    fun matches(metadata: UserscriptMetadata, url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        if (metadata.excludeMatches.any { pattern ->
                MatchPattern.parse(pattern).getOrNull()?.matches(url) == true
            }
        ) {
            return false
        }
        if (metadata.excludes.any { globMatchesUrl(it, url) }) {
            return false
        }
        val matchHit = metadata.matches.any { pattern ->
            MatchPattern.parse(pattern).getOrNull()?.matches(url) == true
        }
        if (matchHit) return true
        return metadata.includes.any { globMatchesUrl(it, url) }
    }

    /**
     * @include/@exclude glob. Tampermonkey treats a pattern
     * without wildcards as a substring/exact-ish rule and supports
     * regex literals `/.../ `; both are handled.
     */
    fun globMatchesUrl(pattern: String, url: String): Boolean {
        val trimmed = pattern.trim()
        if (trimmed.length > 2 && trimmed.startsWith("/") &&
            trimmed.endsWith("/")
        ) {
            val regex = runCatching {
                Regex(trimmed.substring(1, trimmed.length - 1))
            }.getOrNull() ?: return false
            return regex.containsMatchIn(url)
        }
        if (!trimmed.contains('*')) {
            return url == trimmed || url.startsWith(trimmed)
        }
        return MatchPattern.globMatches(trimmed, url)
    }

    /** Regexes for the extension security-policy exemption. */
    fun overrideRegexes(metadata: UserscriptMetadata): List<String> {
        val fromMatches = metadata.matches.mapNotNull { pattern ->
            MatchPattern.parse(pattern).getOrNull()?.toRegexString()
        }
        val fromIncludes = metadata.includes.map { pattern ->
            "^" + MatchPattern.globToRegex(pattern.trim()) + "$"
        }
        return fromMatches + fromIncludes
    }
}

/**
 * @connect rules for GM_xmlhttpRequest. Entries: exact host,
 * `*.domain`, `self` (page host), `localhost`, or `*`.
 * No @connect at all means same-origin only unless the user
 * approves the host at runtime.
 */
object ConnectRules {

    fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()

    fun isSameOrigin(pageUrl: String, targetUrl: String): Boolean {
        val page = runCatching { URI(pageUrl) }.getOrNull() ?: return false
        val target = runCatching { URI(targetUrl) }.getOrNull()
            ?: return false
        return page.scheme?.lowercase() == target.scheme?.lowercase() &&
            page.host?.lowercase() == target.host?.lowercase() &&
            effectivePort(page) == effectivePort(target)
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme?.lowercase() == "https" -> 443
        else -> 80
    }

    fun connectAllows(
        connects: List<String>,
        pageUrl: String,
        targetUrl: String,
    ): Boolean {
        val targetHost = hostOf(targetUrl) ?: return false
        val pageHost = hostOf(pageUrl)
        return connects.any { entry ->
            val rule = entry.trim().lowercase()
            when {
                rule == "*" -> true
                rule == "self" -> targetHost == pageHost
                rule == "localhost" ->
                    targetHost == "localhost" || targetHost == "127.0.0.1"
                rule.startsWith("*.") ->
                    MatchPattern.hostMatches(rule, targetHost)
                else -> rule == targetHost
            }
        }
    }
}

object ScriptHash {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String =
        sha256Hex(text.toByteArray(Charsets.UTF_8))
}

object VersionCompare {
    /** Dotted numeric compare; non-numeric tails compare lexically. */
    fun compare(a: String, b: String): Int {
        val aParts = a.trim().split('.')
        val bParts = b.trim().split('.')
        val length = maxOf(aParts.size, bParts.size)
        for (i in 0 until length) {
            val aPart = aParts.getOrElse(i) { "0" }
            val bPart = bParts.getOrElse(i) { "0" }
            val aNum = aPart.takeWhile { it.isDigit() }.toLongOrNull()
            val bNum = bPart.takeWhile { it.isDigit() }.toLongOrNull()
            val cmp = if (aNum != null && bNum != null) {
                aNum.compareTo(bNum)
            } else {
                aPart.compareTo(bPart)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    fun isNewer(candidate: String, current: String): Boolean =
        compare(candidate, current) > 0
}

/** One cached @require/@resource body, hash-pinned at install. */
data class CachedRequire(
    val url: String,
    val name: String = "",
    val sha256: String,
    val sizeBytes: Int,
    /** JS source for @require; text for @resource. */
    val body: String,
    val isResource: Boolean = false,
)

/** What the install-review screen shows before anything is saved. */
data class InstallReview(
    val metadata: UserscriptMetadata,
    val source: String,
    val sourceSha256: String,
    val sourceSizeBytes: Int,
    val requires: List<CachedRequire>,
    val origin: String,
    /** Existing script id being updated, 0 for a fresh install. */
    val existingId: Long = 0,
    val existingVersion: String? = null,
    val addedGrants: List<String> = emptyList(),
    val hashChanged: Boolean = false,
) {
    val isUpdate: Boolean get() = existingId != 0L
    val nativePermissions: Set<ScriptPermission>
        get() = metadata.requestedPermissions
}

object InstallReviewBuilder {
    fun build(
        source: String,
        metadata: UserscriptMetadata,
        requires: List<CachedRequire>,
        origin: String,
        existingId: Long = 0,
        existingVersion: String? = null,
        existingGrants: List<String> = emptyList(),
        existingHash: String? = null,
    ): InstallReview {
        val hash = ScriptHash.sha256Hex(source)
        return InstallReview(
            metadata = metadata,
            source = source,
            sourceSha256 = hash,
            sourceSizeBytes = source.toByteArray(Charsets.UTF_8).size,
            requires = requires,
            origin = origin,
            existingId = existingId,
            existingVersion = existingVersion,
            addedGrants = metadata.grants.filter { it !in existingGrants },
            hashChanged = existingHash != null && existingHash != hash,
        )
    }
}

/**
 * The native side of the GM authentication boundary, as pure logic.
 *
 * Threat model: page JavaScript must never be able to call GM APIs
 * or impersonate another script. The chain is:
 *  1. Wrapper code runs in the extension's isolated content-script
 *     world; the page cannot see it or its per-injection token
 *     (held only in a closure).
 *  2. GM calls go content -> bridge background via runtime
 *     messages. The background validates the token against its
 *     injection registry (tab + script) before forwarding.
 *  3. Only the background may talk to native over the native port;
 *     native accepts GM calls ONLY on that port, never via
 *     sendNativeMessage from a content script, and re-checks the
 *     asserted script's grants/permissions/connect rules here.
 * A page that somehow emits a native message is rejected by
 * channel; a script cannot name another script because the
 * background asserts identity from the token, not the payload.
 */
object GmCallAuthenticator {

    enum class Channel { BACKGROUND_PORT, CONTENT_NATIVE_MESSAGE }

    data class Decision(val allowed: Boolean, val reason: String = "")

    private fun deny(reason: String) = Decision(false, reason)
    private val allow = Decision(true)

    fun authorize(
        channel: Channel,
        scriptEnabled: Boolean,
        metadata: UserscriptMetadata,
        method: String,
        approvedPermissions: Set<ScriptPermission>,
        pageUrl: String = "",
        targetUrl: String = "",
        approvedConnectHosts: Set<String> = emptySet(),
    ): Decision {
        if (channel != Channel.BACKGROUND_PORT) {
            return deny(
                "GM calls are only accepted from the bridge " +
                    "background script",
            )
        }
        if (!scriptEnabled) return deny("Script is disabled")
        if (metadata.grantNone) {
            return deny("@grant none scripts have no GM APIs")
        }
        val requiredGrants = requiredGrantsFor(method)
            ?: return deny("Unknown GM method")
        if (requiredGrants.isNotEmpty() &&
            requiredGrants.none { metadata.hasGrant(it) }
        ) {
            return deny(
                "Missing @grant ${requiredGrants.first()}",
            )
        }
        val permission = permissionForMethod(method)
        if (permission != null && permission !in approvedPermissions) {
            return Decision(
                false,
                "permission:${permission.id}",
            )
        }
        if (method == "xmlhttpRequest") {
            if (!UserscriptMetadataParser.isHttpUrl(targetUrl)) {
                return deny("GM_xmlhttpRequest needs an http(s) URL")
            }
            val sameOrigin = ConnectRules.isSameOrigin(pageUrl, targetUrl)
            val connectOk = ConnectRules.connectAllows(
                metadata.connects, pageUrl, targetUrl,
            )
            val host = ConnectRules.hostOf(targetUrl).orEmpty()
            if (!sameOrigin && !connectOk &&
                host !in approvedConnectHosts
            ) {
                return Decision(false, "connect:$host")
            }
        }
        if (method == "download" &&
            !UserscriptMetadataParser.isHttpUrl(targetUrl)
        ) {
            return deny("GM_download needs an http(s) URL")
        }
        return allow
    }

    fun requiredGrantsFor(method: String): List<String>? = when (method) {
        "setValue" -> listOf("GM_setValue", "GM.setValue")
        "getValue" -> listOf("GM_getValue", "GM.getValue")
        "deleteValue" -> listOf("GM_deleteValue", "GM.deleteValue")
        "listValues" -> listOf("GM_listValues", "GM.listValues")
        "xmlhttpRequest" ->
            listOf("GM_xmlhttpRequest", "GM.xmlHttpRequest")
        "download" -> listOf("GM_download", "GM.download")
        "openInTab" -> listOf("GM_openInTab", "GM.openInTab")
        "closeTab" -> listOf("GM_openInTab", "GM.openInTab")
        "notification" -> listOf("GM_notification", "GM.notification")
        "setClipboard" -> listOf("GM_setClipboard", "GM.setClipboard")
        "registerMenuCommand" -> listOf(
            "GM_registerMenuCommand", "GM.registerMenuCommand",
        )
        "unregisterMenuCommand" -> listOf(
            "GM_unregisterMenuCommand", "GM_registerMenuCommand",
        )
        "newIdentity" -> listOf("Makoa_newIdentity")
        "getDetectedMedia" -> listOf("Makoa_getDetectedMedia")
        // Always available to granted scripts: logging and menu
        // bookkeeping carry no native power.
        "log", "console" -> emptyList()
        else -> null
    }

    fun permissionForMethod(method: String): ScriptPermission? =
        when (method) {
            "download" -> ScriptPermission.SAVE_TO_FOLDER
            "notification" -> ScriptPermission.NOTIFICATIONS
            "newIdentity" -> ScriptPermission.NEW_IDENTITY
            "getDetectedMedia" -> ScriptPermission.MEDIA_LIST
            else -> null
        }
}
