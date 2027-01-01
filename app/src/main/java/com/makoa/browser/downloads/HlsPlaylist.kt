package com.makoa.browser.downloads

import java.net.URI

/**
 * HLS playlist parsing (RFC 8216 subset the downloader needs).
 * Pure and unit-tested with fixture playlists; fetching is the
 * download engine's job, always over Tor SOCKS.
 */

data class HlsVariant(
    val uri: String,
    val bandwidth: Long = 0,
    val averageBandwidth: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val codecs: String? = null,
    val frameRate: Double = 0.0,
    val audioGroupId: String? = null,
    val subtitlesGroupId: String? = null,
) {
    /** "1080p · 5.2 Mbps" style label for the variant picker. */
    val label: String
        get() {
            val parts = mutableListOf<String>()
            if (height > 0) parts += "${height}p"
            if (width > 0 && height > 0) parts += "${width}×$height"
            val rate = maxOf(bandwidth, averageBandwidth)
            if (rate > 0) parts += formatBitrate(rate)
            if (frameRate > 0) parts += "${frameRate.toInt()} fps"
            return parts.joinToString(" · ").ifEmpty { "Stream" }
        }
}

data class HlsRendition(
    val type: String,
    val groupId: String,
    val name: String,
    val uri: String?,
    val language: String? = null,
    val isDefault: Boolean = false,
)

data class HlsMasterPlaylist(
    val variants: List<HlsVariant>,
    val renditions: List<HlsRendition>,
    val hasDrm: Boolean,
) {
    /** Highest bandwidth (then height) — the manual-download default. */
    fun bestVariant(): HlsVariant? = variants.maxWithOrNull(
        compareBy<HlsVariant> { maxOf(it.bandwidth, it.averageBandwidth) }
            .thenBy { it.height }
            .thenBy { it.width },
    )

    /** Sorted best-first for display. */
    fun variantsByQuality(): List<HlsVariant> = variants.sortedWith(
        compareByDescending<HlsVariant> { maxOf(it.bandwidth, it.averageBandwidth) }
            .thenByDescending { it.height },
    )

    fun audioRenditionFor(variant: HlsVariant): HlsRendition? {
        val group = variant.audioGroupId ?: return null
        val candidates = renditions.filter {
            it.type.equals("AUDIO", ignoreCase = true) && it.groupId == group && it.uri != null
        }
        return candidates.firstOrNull { it.isDefault } ?: candidates.firstOrNull()
    }
}

data class HlsKey(
    val method: String,
    val uri: String?,
    val ivHex: String?,
    val keyFormat: String? = null,
) {
    val isClear: Boolean get() = method.equals("NONE", ignoreCase = true)
    val isAes128: Boolean get() = method.equals("AES-128", ignoreCase = true)

    /** SAMPLE-AES / FairPlay / Widevine-style key formats are DRM. */
    val isDrm: Boolean
        get() = !isClear && !isAes128 ||
            (keyFormat != null && !keyFormat.equals("identity", ignoreCase = true))
}

data class HlsSegment(
    val uri: String,
    val durationSeconds: Double,
    val mediaSequence: Long,
    val key: HlsKey? = null,
    /** Byte range within [uri], when EXT-X-BYTERANGE is used. */
    val byteRangeLength: Long? = null,
    val byteRangeOffset: Long? = null,
    val discontinuityBefore: Boolean = false,
)

data class HlsMediaPlaylist(
    val segments: List<HlsSegment>,
    val targetDurationSeconds: Int,
    val mediaSequenceStart: Long,
    val isLive: Boolean,
    /** EXT-X-MAP initialization segment (fMP4), if any. */
    val initSegmentUri: String? = null,
    val initByteRangeLength: Long? = null,
    val initByteRangeOffset: Long? = null,
    val hasDrm: Boolean = false,
) {
    val totalDurationSeconds: Double get() = segments.sumOf { it.durationSeconds }
}

object HlsPlaylist {

    fun isMasterPlaylist(text: String): Boolean =
        text.lineSequence().any { it.trimStart().startsWith("#EXT-X-STREAM-INF") }

    fun parseMaster(text: String, baseUrl: String): HlsMasterPlaylist {
        val variants = mutableListOf<HlsVariant>()
        val renditions = mutableListOf<HlsRendition>()
        var hasDrm = false
        var pendingAttrs: Map<String, String>? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingAttrs = parseAttributes(line.substringAfter(':'))
                }
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    renditions += HlsRendition(
                        type = attrs["TYPE"].orEmpty(),
                        groupId = attrs["GROUP-ID"].orEmpty(),
                        name = attrs["NAME"].orEmpty(),
                        uri = attrs["URI"]?.let { resolve(baseUrl, it) },
                        language = attrs["LANGUAGE"],
                        isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                    )
                }
                line.startsWith("#EXT-X-SESSION-KEY:") -> {
                    val key = parseKey(parseAttributes(line.substringAfter(':')), baseUrl)
                    if (key.isDrm) hasDrm = true
                }
                line.isNotEmpty() && !line.startsWith("#") && pendingAttrs != null -> {
                    val attrs = pendingAttrs
                    pendingAttrs = null
                    val resolution = attrs["RESOLUTION"]
                        ?.split('x', 'X')
                        ?.mapNotNull { it.trim().toIntOrNull() }
                    variants += HlsVariant(
                        uri = resolve(baseUrl, line),
                        bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0,
                        averageBandwidth =
                            attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0,
                        width = resolution?.getOrNull(0) ?: 0,
                        height = resolution?.getOrNull(1) ?: 0,
                        codecs = attrs["CODECS"],
                        frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull() ?: 0.0,
                        audioGroupId = attrs["AUDIO"],
                        subtitlesGroupId = attrs["SUBTITLES"],
                    )
                }
            }
        }
        return HlsMasterPlaylist(variants, renditions, hasDrm)
    }

    fun parseMedia(text: String, baseUrl: String): HlsMediaPlaylist {
        val segments = mutableListOf<HlsSegment>()
        var targetDuration = 0
        var sequenceStart = 0L
        var sequence = 0L
        var sawEndList = false
        var initUri: String? = null
        var initRangeLength: Long? = null
        var initRangeOffset: Long? = null
        var currentKey: HlsKey? = null
        var hasDrm = false
        var pendingDuration = 0.0
        var pendingRangeLength: Long? = null
        var pendingRangeOffset: Long? = null
        var lastRangeEnd: Long? = null
        var discontinuity = false

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-TARGETDURATION:") ->
                    targetDuration = line.substringAfter(':').trim().toIntOrNull() ?: 0
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    sequenceStart = line.substringAfter(':').trim().toLongOrNull() ?: 0
                    sequence = sequenceStart
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    currentKey = parseKey(parseAttributes(line.substringAfter(':')), baseUrl)
                    if (currentKey.isDrm) hasDrm = true
                    if (currentKey.isClear) currentKey = null
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    initUri = attrs["URI"]?.let { resolve(baseUrl, it) }
                    val range = attrs["BYTERANGE"]?.let { parseByteRange(it, null) }
                    initRangeLength = range?.first
                    initRangeOffset = range?.second
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val range = parseByteRange(
                        line.substringAfter(':').trim(),
                        lastRangeEnd,
                    )
                    pendingRangeLength = range?.first
                    pendingRangeOffset = range?.second
                }
                line.startsWith("#EXT-X-DISCONTINUITY") -> discontinuity = true
                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line.substringAfter(':')
                        .substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                }
                line == "#EXT-X-ENDLIST" -> sawEndList = true
                line.isNotEmpty() && !line.startsWith("#") -> {
                    segments += HlsSegment(
                        uri = resolve(baseUrl, line),
                        durationSeconds = pendingDuration,
                        mediaSequence = sequence,
                        key = currentKey,
                        byteRangeLength = pendingRangeLength,
                        byteRangeOffset = pendingRangeOffset,
                        discontinuityBefore = discontinuity,
                    )
                    if (pendingRangeLength != null) {
                        lastRangeEnd = (pendingRangeOffset ?: 0) + pendingRangeLength
                    }
                    sequence++
                    pendingDuration = 0.0
                    pendingRangeLength = null
                    pendingRangeOffset = null
                    discontinuity = false
                }
            }
        }
        return HlsMediaPlaylist(
            segments = segments,
            targetDurationSeconds = targetDuration,
            mediaSequenceStart = sequenceStart,
            isLive = !sawEndList,
            initSegmentUri = initUri,
            initByteRangeLength = initRangeLength,
            initByteRangeOffset = initRangeOffset,
            hasDrm = hasDrm,
        )
    }

    private fun parseKey(attrs: Map<String, String>, baseUrl: String): HlsKey =
        HlsKey(
            method = attrs["METHOD"].orEmpty(),
            uri = attrs["URI"]?.let { resolve(baseUrl, it) },
            ivHex = attrs["IV"],
            keyFormat = attrs["KEYFORMAT"],
        )

    /** "length[@offset]"; offset defaults to end of previous range. */
    private fun parseByteRange(
        value: String,
        previousEnd: Long?,
    ): Pair<Long, Long>? {
        val parts = value.trim().split('@')
        val length = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        val offset = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: previousEnd ?: 0L
        return length to offset
    }

    /** Attribute list: KEY=value,KEY="quoted,value",KEY=123. */
    fun parseAttributes(text: String): Map<String, String> {
        val attrs = mutableMapOf<String, String>()
        var i = 0
        while (i < text.length) {
            while (i < text.length && (text[i] == ',' || text[i].isWhitespace())) i++
            if (i >= text.length) break
            val eq = text.indexOf('=', i)
            if (eq < 0) break
            val key = text.substring(i, eq).trim().uppercase()
            i = eq + 1
            val value: String
            if (i < text.length && text[i] == '"') {
                val end = text.indexOf('"', i + 1)
                if (end < 0) {
                    value = text.substring(i + 1)
                    i = text.length
                } else {
                    value = text.substring(i + 1, end)
                    i = end + 1
                }
            } else {
                val end = text.indexOf(',', i)
                if (end < 0) {
                    value = text.substring(i).trim()
                    i = text.length
                } else {
                    value = text.substring(i, end).trim()
                    i = end
                }
            }
            if (key.isNotEmpty()) attrs[key] = value
        }
        return attrs
    }

    fun resolve(baseUrl: String, ref: String): String {
        val trimmed = ref.trim()
        return try {
            URI(baseUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            trimmed
        }
    }

    /** AES-128 IV: explicit hex, else media sequence as 128-bit BE. */
    fun ivForSegment(key: HlsKey, mediaSequence: Long): ByteArray {
        val iv = ByteArray(16)
        val hex = key.ivHex?.trim()?.removePrefix("0x")?.removePrefix("0X")
        if (!hex.isNullOrEmpty()) {
            val padded = hex.padStart(32, '0').takeLast(32)
            for (i in 0 until 16) {
                iv[i] = padded.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
            }
            return iv
        }
        var value = mediaSequence
        for (i in 15 downTo 8) {
            iv[i] = (value and 0xFF).toByte()
            value = value ushr 8
        }
        return iv
    }
}

fun formatBitrate(bitsPerSecond: Long): String = when {
    bitsPerSecond >= 1_000_000 ->
        String.format(java.util.Locale.US, "%.1f Mbps", bitsPerSecond / 1_000_000.0)
    bitsPerSecond >= 1_000 ->
        String.format(java.util.Locale.US, "%.0f kbps", bitsPerSecond / 1_000.0)
    else -> "$bitsPerSecond bps"
}
