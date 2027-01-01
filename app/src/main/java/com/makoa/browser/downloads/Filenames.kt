package com.makoa.browser.downloads

import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Filename derivation/sanitization for downloads. Pure and
 * unit-tested. Names come from Content-Disposition, then the URL
 * path, then a kind-based fallback; always sanitized so a hostile
 * server cannot path-traverse or produce an unusable name.
 */
object Filenames {

    private val illegalChars = Regex("""[/\\:*?"<>|\u0000-\u001F\u007F]""")
    private const val MAX_NAME_LENGTH = 180

    /** Parses filename= / filename*= from a Content-Disposition header. */
    fun fromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        // RFC 5987: filename*=UTF-8''percent-encoded
        Regex("""filename\*\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)?.trim()?.let { raw ->
                val encoded = raw.substringAfter("''", raw).trim().trim('"')
                val decoded = runCatching {
                    URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
                }.getOrDefault(encoded)
                if (decoded.isNotBlank()) return decoded
            }
        Regex("""filename\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)?.let {
                if (it.isNotBlank()) return it
            }
        Regex("""filename\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)?.trim()?.trim('"')?.let {
                if (it.isNotBlank()) return it
            }
        return null
    }

    fun fromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/', "")
        if (last.isBlank()) return null
        val decoded = runCatching {
            URLDecoder.decode(last, StandardCharsets.UTF_8.name())
        }.getOrDefault(last)
        return decoded.takeIf { it.isNotBlank() }
    }

    /**
     * Makes [raw] safe as a single file name: strips directories,
     * illegal characters, leading dots (hidden files), trailing
     * dots/spaces, and caps length while preserving the extension.
     */
    fun sanitize(raw: String, fallback: String = "download"): String {
        var name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        name = illegalChars.replace(name, "_")
        name = name.trim().trimStart('.').trimEnd('.', ' ')
        if (name.isBlank()) name = fallback
        if (name.length > MAX_NAME_LENGTH) {
            val ext = extensionOf(name)
            val stem = name.removeSuffix(".$ext")
            val keep = (MAX_NAME_LENGTH - ext.length - 1).coerceAtLeast(1)
            name = if (ext.isNotEmpty()) "${stem.take(keep)}.$ext" else name.take(MAX_NAME_LENGTH)
        }
        return name
    }

    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return ""
        val ext = name.substring(dot + 1)
        return if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() }) {
            ext.lowercase()
        } else {
            ""
        }
    }

    /** Ensures [name] ends with [extension] (without dot), replacing a wrong one only if asked. */
    fun withExtension(name: String, extension: String, replace: Boolean = false): String {
        val ext = extension.trim().trimStart('.').lowercase()
        if (ext.isEmpty()) return name
        val current = extensionOf(name)
        return when {
            current == ext -> name
            current.isEmpty() -> "$name.$ext"
            replace -> name.dropLast(current.length + 1) + ".$ext"
            else -> name
        }
    }

    /** "video.mp4" -> "video (1).mp4" until unused. [exists] is case-insensitive. */
    fun unique(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val ext = extensionOf(name)
        val stem = if (ext.isNotEmpty()) name.dropLast(ext.length + 1) else name
        var counter = 1
        while (true) {
            val candidate = if (ext.isNotEmpty()) {
                "$stem ($counter).$ext"
            } else {
                "$stem ($counter)"
            }
            if (!exists(candidate)) return candidate
            counter++
        }
    }

    /** Extension implied by a MIME type, for names that lack one. */
    fun extensionForMime(mimeType: String?): String? =
        when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "video/x-matroska" -> "mkv"
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            "audio/aac" -> "aac"
            "audio/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/flac" -> "flac"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/avif" -> "avif"
            "image/svg+xml" -> "svg"
            "text/vtt" -> "vtt"
            "application/x-subrip" -> "srt"
            else -> null
        }

    /** Full derivation: disposition > URL > fallback, sanitized, extension ensured. */
    fun derive(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        fallbackStem: String,
    ): String {
        val raw = fromContentDisposition(contentDisposition)
            ?: fromUrl(url)
            ?: fallbackStem
        var name = sanitize(raw, fallbackStem)
        val mimeExt = extensionForMime(mimeType)
        if (extensionOf(name).isEmpty() && mimeExt != null) {
            name = withExtension(name, mimeExt)
        }
        return name
    }
}
