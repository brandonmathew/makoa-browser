package com.makoa.browser.downloads

/**
 * Minimal DASH (.mpd) inspection: enough to list representations
 * honestly in the UI and detect DRM. DASH downloading/remuxing is
 * not implemented in Phase 2 (SegmentTemplate/Timeline + separate
 * audio/video adaptation sets need their own pipeline); the UI
 * labels DASH items unsupported instead of faking a download.
 * Pure and unit-tested.
 */

data class DashRepresentation(
    val id: String?,
    val bandwidth: Long,
    val width: Int,
    val height: Int,
    val mimeType: String?,
    val codecs: String?,
) {
    val label: String
        get() {
            val parts = mutableListOf<String>()
            if (height > 0) parts += "${height}p"
            if (bandwidth > 0) parts += formatBitrate(bandwidth)
            mimeType?.let { parts += it }
            return parts.joinToString(" · ").ifEmpty { "Representation" }
        }
}

data class DashManifestInfo(
    val isDynamic: Boolean,
    val representations: List<DashRepresentation>,
    val hasDrm: Boolean,
    val adaptationSetCount: Int,
)

object DashManifest {

    private val representationRegex =
        Regex("""<Representation\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val adaptationSetRegex =
        Regex("""<AdaptationSet\b""", RegexOption.IGNORE_CASE)
    private val attrRegex =
        Regex("""([A-Za-z_][\w:.-]*)\s*=\s*"([^"]*)"|([A-Za-z_][\w:.-]*)\s*=\s*'([^']*)'""")

    fun parse(xml: String): DashManifestInfo {
        val isDynamic = Regex("""type\s*=\s*"dynamic"""", RegexOption.IGNORE_CASE)
            .containsMatchIn(xml)
        // ContentProtection elements indicate DRM (Widevine/PlayReady).
        val hasDrm = xml.contains("ContentProtection", ignoreCase = true)
        val representations = representationRegex.findAll(xml).map { match ->
            val attrs = parseAttrs(match.groupValues[1])
            DashRepresentation(
                id = attrs["id"],
                bandwidth = attrs["bandwidth"]?.toLongOrNull() ?: 0,
                width = attrs["width"]?.toIntOrNull() ?: 0,
                height = attrs["height"]?.toIntOrNull() ?: 0,
                mimeType = attrs["mimeType"] ?: attrs["mimetype"],
                codecs = attrs["codecs"],
            )
        }.toList()
        return DashManifestInfo(
            isDynamic = isDynamic,
            representations = representations,
            hasDrm = hasDrm,
            adaptationSetCount = adaptationSetRegex.findAll(xml).count(),
        )
    }

    private fun parseAttrs(text: String): Map<String, String> {
        val attrs = mutableMapOf<String, String>()
        for (match in attrRegex.findAll(text)) {
            val key = match.groupValues[1].ifEmpty { match.groupValues[3] }
            val value = match.groupValues[2].ifEmpty { match.groupValues[4] }
            if (key.isNotEmpty()) attrs[key] = value
        }
        return attrs
    }
}
