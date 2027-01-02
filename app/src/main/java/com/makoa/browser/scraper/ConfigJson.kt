package com.makoa.browser.scraper

import com.makoa.browser.media.MediaKind

/**
 * Site-config JSON import/export. A small strict JSON parser (no
 * Android org.json, so it is pure-JVM testable) with size/depth
 * caps for hostile input. Imported configs are data only: unknown
 * fields are ignored, every field is type-checked and clamped,
 * and the result must pass [SiteConfigValidator] before saving.
 * The save-folder URI is never exported (it is a device grant,
 * meaningless and leaky elsewhere) and never imported.
 */
object ConfigJson {

    const val FORMAT_VERSION = 1
    const val MAX_IMPORT_CHARS = 256 * 1024

    fun export(config: SiteConfig): String {
        val fields = linkedMapOf<String, Any?>(
            "format" to "makoa-site-config",
            "version" to FORMAT_VERSION,
            "name" to config.name,
            "listingMode" to config.listingMode.id,
            "listingTemplate" to config.listingTemplate,
            "startUrl" to config.startUrl,
            "urlListText" to config.urlListText,
            "startPage" to config.startPage,
            "idRangeStart" to config.idRangeStart,
            "idRangeEnd" to config.idRangeEnd,
            "itemPattern" to config.itemPattern,
            "itemRegex" to config.itemRegex,
            "itemSelector" to config.itemSelector,
            "nextLinkSelector" to config.nextLinkSelector,
            "mediaRule" to config.mediaRule.id,
            "mediaSelector" to config.mediaSelector,
            "mediaUrlPattern" to config.mediaUrlPattern,
            "allowedKinds" to config.allowedKinds.map { it.name },
            "filenameTemplate" to config.filenameTemplate,
            "hlsQuality" to config.hlsQuality.id,
            "inaccessibleTimeoutSec" to config.inaccessibleTimeoutSec,
            "rotateEverySuccesses" to config.rotateEverySuccesses,
            "rotateOnFailure" to config.rotateOnFailure,
            "skipExisting" to config.skipExisting,
            "delayBetweenItemsSec" to config.delayBetweenItemsSec,
            "crawlMode" to config.crawlMode.id,
        )
        return MiniJson.write(fields)
    }

    /** Parses one config, or a {"configs":[...]} bundle's first. */
    fun import(text: String): Result<SiteConfig> {
        val all = importAll(text)
        return all.map { configs ->
            configs.firstOrNull()
                ?: throw IllegalArgumentException("No config in file")
        }
    }

    fun importAll(text: String): Result<List<SiteConfig>> = runCatching {
        require(text.length <= MAX_IMPORT_CHARS) { "Import file too large" }
        val root = MiniJson.parse(text)
        val maps: List<Map<String, Any?>> = when (root) {
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val map = root as Map<String, Any?>
                val bundle = map["configs"] as? List<*>
                if (bundle != null) {
                    require(bundle.size <= 100) { "Too many configs in file" }
                    bundle.map {
                        @Suppress("UNCHECKED_CAST")
                        it as? Map<String, Any?>
                            ?: throw IllegalArgumentException(
                                "Config entry is not an object",
                            )
                    }
                } else {
                    listOf(map)
                }
            }
            is List<*> -> {
                require(root.size <= 100) { "Too many configs in file" }
                root.map {
                    @Suppress("UNCHECKED_CAST")
                    it as? Map<String, Any?>
                        ?: throw IllegalArgumentException(
                            "Config entry is not an object",
                        )
                }
            }
            else -> throw IllegalArgumentException("Not a site config file")
        }
        maps.map { fromMap(it) }
    }

    private fun fromMap(map: Map<String, Any?>): SiteConfig {
        fun str(key: String, max: Int = 4096): String =
            (map[key] as? String)?.take(max) ?: ""

        fun int(key: String, default: Int): Int =
            (map[key] as? Number)?.toInt() ?: default

        fun long(key: String, default: Long): Long =
            (map[key] as? Number)?.toLong() ?: default

        fun bool(key: String, default: Boolean): Boolean =
            map[key] as? Boolean ?: default

        val kinds = (map["allowedKinds"] as? List<*>)
            ?.mapNotNull { entry ->
                MediaKind.entries.firstOrNull { it.name == entry }
            }
            ?.toSet()
            ?.takeIf { it.isNotEmpty() }
            ?: SiteConfig.DEFAULT_KINDS

        val config = SiteConfig(
            id = 0, // imported configs are always new rows
            name = str("name", SiteConfigValidator.MAX_NAME_LENGTH + 20),
            listingMode = ListingMode.fromId(str("listingMode", 64)),
            listingTemplate = str("listingTemplate", 4096),
            startUrl = str("startUrl", 4096),
            urlListText = str("urlListText", 128 * 1024),
            startPage = int("startPage", 1),
            idRangeStart = long("idRangeStart", 1),
            idRangeEnd = long("idRangeEnd", 0),
            itemPattern = str("itemPattern", 4096),
            itemRegex = str("itemRegex", SafeRegex.MAX_PATTERN_LENGTH + 64),
            itemSelector = str("itemSelector", 1024),
            nextLinkSelector = str("nextLinkSelector", 1024),
            mediaRule = MediaRule.fromId(str("mediaRule", 64)),
            mediaSelector = str("mediaSelector", 1024),
            mediaUrlPattern = str(
                "mediaUrlPattern",
                SafeRegex.MAX_PATTERN_LENGTH + 64,
            ),
            allowedKinds = kinds,
            saveFolderUri = null,
            saveFolderName = null,
            filenameTemplate = str("filenameTemplate", 256)
                .ifEmpty { "{id}.mp4" },
            hlsQuality = HlsQualityRule.fromId(str("hlsQuality", 64)),
            inaccessibleTimeoutSec = int("inaccessibleTimeoutSec", 15),
            rotateEverySuccesses = int("rotateEverySuccesses", 5),
            rotateOnFailure = bool("rotateOnFailure", true),
            skipExisting = bool("skipExisting", true),
            delayBetweenItemsSec = int("delayBetweenItemsSec", 0),
            crawlMode = CrawlMode.fromId(str("crawlMode", 64)),
        )
        val errors = SiteConfigValidator.validate(config)
        require(errors.isEmpty()) {
            "Imported config is invalid: ${errors.joinToString("; ")}"
        }
        return config
    }
}

/** Minimal strict JSON reader/writer with hostile-input caps. */
internal object MiniJson {

    private const val MAX_DEPTH = 32
    private const val MAX_NODES = 10_000

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.readValue(0)
        parser.skipWhitespace()
        require(parser.atEnd()) { "Trailing content after JSON value" }
        return value
    }

    fun write(value: Any?): String {
        val out = StringBuilder()
        writeValue(out, value, indent = 0)
        out.append('\n')
        return out.toString()
    }

    private fun writeValue(out: StringBuilder, value: Any?, indent: Int) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(value.toString())
            is Number -> out.append(value.toString())
            is String -> writeString(out, value)
            is Map<*, *> -> {
                if (value.isEmpty()) {
                    out.append("{}")
                    return
                }
                out.append("{\n")
                val entries = value.entries.toList()
                entries.forEachIndexed { index, (key, entryValue) ->
                    out.append("  ".repeat(indent + 1))
                    writeString(out, key.toString())
                    out.append(": ")
                    writeValue(out, entryValue, indent + 1)
                    if (index < entries.lastIndex) out.append(',')
                    out.append('\n')
                }
                out.append("  ".repeat(indent)).append('}')
            }
            is List<*> -> {
                if (value.isEmpty()) {
                    out.append("[]")
                    return
                }
                val allScalar = value.all { it !is Map<*, *> && it !is List<*> }
                if (allScalar) {
                    out.append('[')
                    value.forEachIndexed { index, item ->
                        if (index > 0) out.append(", ")
                        writeValue(out, item, indent)
                    }
                    out.append(']')
                } else {
                    out.append("[\n")
                    value.forEachIndexed { index, item ->
                        out.append("  ".repeat(indent + 1))
                        writeValue(out, item, indent + 1)
                        if (index < value.lastIndex) out.append(',')
                        out.append('\n')
                    }
                    out.append("  ".repeat(indent)).append(']')
                }
            }
            else -> writeString(out, value.toString())
        }
    }

    private fun writeString(out: StringBuilder, text: String) {
        out.append('"')
        for (char in text) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (char.code < 0x20) {
                    out.append("\\u%04x".format(char.code))
                } else {
                    out.append(char)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var pos = 0
        private var nodes = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        fun readValue(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "JSON nested too deeply" }
            require(++nodes <= MAX_NODES) { "JSON has too many values" }
            skipWhitespace()
            require(pos < text.length) { "Unexpected end of JSON" }
            return when (text[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // {
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (pos < text.length && text[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                require(pos < text.length && text[pos] == '"') {
                    "Expected object key"
                }
                val key = readString()
                require(key.length <= 128) { "JSON key too long" }
                skipWhitespace()
                require(pos < text.length && text[pos] == ':') {
                    "Expected ':' in object"
                }
                pos++
                map[key] = readValue(depth + 1)
                require(map.size <= 256) { "JSON object too large" }
                skipWhitespace()
                require(pos < text.length) { "Unterminated object" }
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException(
                        "Expected ',' or '}' in object",
                    )
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // [
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < text.length && text[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list += readValue(depth + 1)
                require(list.size <= 2000) { "JSON array too large" }
                skipWhitespace()
                require(pos < text.length) { "Unterminated array" }
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException(
                        "Expected ',' or ']' in array",
                    )
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (pos < text.length) {
                val char = text[pos++]
                when (char) {
                    '"' -> return out.toString()
                    '\\' -> {
                        require(pos < text.length) { "Unterminated escape" }
                        when (val esc = text[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                require(pos + 4 <= text.length) {
                                    "Bad unicode escape"
                                }
                                val hex = text.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException(
                                        "Bad unicode escape",
                                    )
                                out.append(code.toChar())
                            }
                            else -> throw IllegalArgumentException(
                                "Bad escape '\\$esc'",
                            )
                        }
                    }
                    else -> {
                        require(char.code >= 0x20) {
                            "Control character in string"
                        }
                        out.append(char)
                    }
                }
                require(out.length <= 256 * 1024) { "JSON string too long" }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            require(text.startsWith(word, pos)) { "Invalid JSON literal" }
            pos += word.length
            return value
        }

        private fun readNumber(): Number {
            val start = pos
            if (pos < text.length && text[pos] == '-') pos++
            while (pos < text.length &&
                (text[pos].isDigit() || text[pos] in ".eE+-")
            ) {
                pos++
            }
            require(pos > start) { "Invalid JSON value" }
            val raw = text.substring(start, pos)
            return raw.toLongOrNull()
                ?: raw.toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid JSON number")
        }
    }
}
