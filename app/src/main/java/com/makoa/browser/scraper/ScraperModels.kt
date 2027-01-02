package com.makoa.browser.scraper

import com.makoa.browser.downloads.Filenames
import com.makoa.browser.media.MediaKind
import java.net.URI

/** How the scraper enumerates listing pages / items. */
enum class ListingMode(val id: String, val label: String) {
    PAGE_TEMPLATE("page_template", "Page template"),
    NEXT_LINK("next_link", "Next link"),
    ID_RANGE("id_range", "Item ID range"),
    URL_LIST("url_list", "URL list"),
    ;

    companion object {
        fun fromId(id: String?): ListingMode =
            entries.firstOrNull { it.id == id } ?: PAGE_TEMPLATE
    }
}

enum class CrawlMode(val id: String, val label: String) {
    VISIBLE_TAB("visible_tab", "Visible tab"),
    BACKGROUND_FETCH("background_fetch", "Background fetch"),
    ;

    companion object {
        fun fromId(id: String?): CrawlMode =
            entries.firstOrNull { it.id == id } ?: VISIBLE_TAB
    }
}

enum class MediaRule(val id: String, val label: String) {
    SNIFF("sniff", "Auto-detect (sniffer)"),
    SELECTOR("selector", "CSS selector"),
    URL_PATTERN("url_pattern", "URL pattern"),
    ;

    companion object {
        fun fromId(id: String?): MediaRule =
            entries.firstOrNull { it.id == id } ?: SNIFF
    }
}

/** HLS variant choice for scraper downloads. Default: highest. */
enum class HlsQualityRule(val id: String, val label: String, val maxHeight: Int) {
    HIGHEST("highest", "Highest available", Int.MAX_VALUE),
    MAX_1080("max_1080", "Up to 1080p", 1080),
    MAX_720("max_720", "Up to 720p", 720),
    MAX_480("max_480", "Up to 480p", 480),
    LOWEST("lowest", "Lowest / fastest", 0),
    ;

    companion object {
        fun fromId(id: String?): HlsQualityRule =
            entries.firstOrNull { it.id == id } ?: HIGHEST
    }
}

/**
 * One saved site config. Stored on-device only (Room); exported /
 * imported as JSON only by explicit user action. Contains no code:
 * patterns are data, validated before use, and regexes are
 * length-capped and run through [SafeRegex].
 *
 * The design-target shape (docs/PLAN.md §2): listing template
 * `http://example.onion/page/{page}`, item pattern `/video/{id}`,
 * filename `{id}.mp4`, identity rotation every 5 successes. Every
 * part of that is configurable for sites shaped differently.
 */
data class SiteConfig(
    val id: Long = 0,
    val name: String = "",
    val listingMode: ListingMode = ListingMode.PAGE_TEMPLATE,
    /** e.g. http://example.onion/page/{page} or .../list?page={page}. */
    val listingTemplate: String = "",
    /** NEXT_LINK: first listing URL. ID_RANGE: item template with {id}. */
    val startUrl: String = "",
    /** URL_LIST: one listing or item URL per line. */
    val urlListText: String = "",
    val startPage: Int = 1,
    /** ID_RANGE bounds (inclusive). End < start = run until stopped. */
    val idRangeStart: Long = 1,
    val idRangeEnd: Long = 0,
    /** Item URL template/pattern, e.g. /video/{id} or full URL. */
    val itemPattern: String = "",
    /** Optional regex with one capture group (or named group id). */
    val itemRegex: String = "",
    /** Optional CSS selector for item links on listing pages. */
    val itemSelector: String = "",
    /** Optional CSS selector for the next-page link. */
    val nextLinkSelector: String = "",
    val mediaRule: MediaRule = MediaRule.SNIFF,
    /** SELECTOR: element whose src/href is the media. */
    val mediaSelector: String = "",
    /** URL_PATTERN: regex a detected media URL must match. */
    val mediaUrlPattern: String = "",
    /** Allowed kinds; empty set in storage means all downloadable. */
    val allowedKinds: Set<MediaKind> = DEFAULT_KINDS,
    /** SAF tree URI; null = global download folder / app folder. */
    val saveFolderUri: String? = null,
    val saveFolderName: String? = null,
    val filenameTemplate: String = "{id}.mp4",
    val hlsQuality: HlsQualityRule = HlsQualityRule.HIGHEST,
    /** Seconds to wait for an item URL to route before skipping. */
    val inaccessibleTimeoutSec: Int = 15,
    /** New Tor identity after this many successful saves; 0 = never. */
    val rotateEverySuccesses: Int = 5,
    /** Rotate identity + retry on item/page failure (quota). */
    val rotateOnFailure: Boolean = true,
    val skipExisting: Boolean = true,
    val delayBetweenItemsSec: Int = 0,
    val crawlMode: CrawlMode = CrawlMode.VISIBLE_TAB,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    /** First listing URL for template/next-link modes. */
    fun firstListingUrl(): String? = when (listingMode) {
        ListingMode.PAGE_TEMPLATE -> listingUrlForPage(startPage)
        ListingMode.NEXT_LINK -> startUrl.trim().takeIf { it.isNotEmpty() }
        ListingMode.ID_RANGE, ListingMode.URL_LIST -> null
    }

    fun listingUrlForPage(page: Int): String? {
        val template = listingTemplate.trim()
        if (template.isEmpty()) return null
        return template.replace("{page}", page.toString())
    }

    fun itemUrlForId(itemId: String): String? {
        val template = startUrl.trim()
        if (template.isEmpty() || !template.contains("{id}")) return null
        return template.replace("{id}", itemId)
    }

    fun urlList(): List<String> = urlListText.lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    companion object {
        val DEFAULT_KINDS: Set<MediaKind> = setOf(
            MediaKind.HLS,
            MediaKind.VIDEO_FILE,
            MediaKind.AUDIO_FILE,
            MediaKind.IMAGE,
        )

        /** Generic starter config; no real site data. */
        fun example(): SiteConfig = SiteConfig(
            name = "Example onion listing",
            listingTemplate = "http://example.onion/page/{page}",
            itemPattern = "/video/{id}",
        )
    }
}

/** One matched item link from a listing page. */
data class ItemLink(
    val url: String,
    val id: String,
    val text: String = "",
)

/**
 * Regex safety for user/imported patterns: length cap, no nested
 * quantifier shapes that classically backtrack catastrophically,
 * and matching against a length-capped input. Java regex has no
 * match timeout, so the input cap + shape rejection is the guard;
 * patterns are data only and never executed as code.
 */
object SafeRegex {
    const val MAX_PATTERN_LENGTH = 512
    const val MAX_INPUT_LENGTH = 4096

    private val nestedQuantifier = Regex("""\([^)]*[+*]\)[+*]""")
    private val backreference = Regex("""\\[1-9]""")

    /** Returns an error message, or null when the pattern is usable. */
    fun validate(pattern: String): String? {
        if (pattern.isEmpty()) return null
        if (pattern.length > MAX_PATTERN_LENGTH) {
            return "Pattern is too long (max $MAX_PATTERN_LENGTH characters)"
        }
        if (nestedQuantifier.containsMatchIn(pattern)) {
            return "Pattern has a nested quantifier that can hang matching"
        }
        if (backreference.containsMatchIn(pattern)) {
            return "Pattern backreferences are not allowed"
        }
        return try {
            Regex(pattern)
            null
        } catch (e: Exception) {
            "Invalid regular expression"
        }
    }

    fun compile(pattern: String): Regex? =
        if (pattern.isEmpty() || validate(pattern) != null) {
            null
        } else {
            runCatching { Regex(pattern) }.getOrNull()
        }

    /** First capture group (or whole match) against capped input. */
    fun firstGroup(pattern: String, input: String): String? {
        val regex = compile(pattern) ?: return null
        val capped = input.take(MAX_INPUT_LENGTH)
        val match = regex.find(capped) ?: return null
        return match.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }
            ?: match.value
    }

    fun matches(pattern: String, input: String): Boolean {
        val regex = compile(pattern) ?: return false
        return regex.containsMatchIn(input.take(MAX_INPUT_LENGTH))
    }
}

/**
 * Item-link matching + ID extraction. Pure and unit-tested.
 *
 * Matching precedence: CSS selector filtering happens at page
 * collection time (extension/background parser); here a link is an
 * item when it matches [SiteConfig.itemRegex] (if set) or the
 * `{id}` template in [SiteConfig.itemPattern] (path or full URL).
 * With neither set, any http(s) link is an item and the ID falls
 * back to the last path segment.
 */
object ItemMatcher {

    fun extractId(config: SiteConfig, url: String): String? {
        val clean = url.trim()
        if (clean.isEmpty()) return null
        if (config.itemRegex.isNotBlank()) {
            return SafeRegex.firstGroup(config.itemRegex.trim(), clean)
                ?.let { sanitizeId(it) }
        }
        val pattern = config.itemPattern.trim()
        if (pattern.contains("{id}")) {
            return extractFromTemplate(pattern, clean)?.let { sanitizeId(it) }
        }
        if (pattern.isNotEmpty()) {
            // Plain substring pattern: must appear; ID is last segment.
            if (!clean.contains(pattern)) return null
        }
        return lastPathSegment(clean)?.let { sanitizeId(it) }
    }

    fun isItem(config: SiteConfig, url: String): Boolean {
        if (!isHttpUrl(url)) return false
        // Selector-only configs: collection already filtered; still
        // require an extractable ID so files can be named/deduped.
        return extractId(config, url) != null
    }

    /** Matches + dedupes by ID, preserving listing order. */
    fun matchItems(
        config: SiteConfig,
        links: List<PageLink>,
    ): List<ItemLink> {
        val seen = mutableSetOf<String>()
        val items = mutableListOf<ItemLink>()
        for (link in links) {
            val url = link.url.trim()
            if (!isHttpUrl(url)) continue
            val id = extractId(config, url) ?: continue
            if (!seen.add(id)) continue
            items += ItemLink(url = url, id = id, text = link.text.trim())
        }
        return items
    }

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)

    /**
     * Template like `/video/{id}` or `http://example.onion/v/{id}?x=1`:
     * the literal parts must appear in order; {id} captures up to the
     * next literal or a path/query/fragment delimiter.
     */
    fun extractFromTemplate(template: String, url: String): String? {
        val parts = template.split("{id}")
        if (parts.size != 2) return null
        val (prefix, suffix) = parts
        val target = if (prefix.startsWith("http://", true) ||
            prefix.startsWith("https://", true)
        ) {
            url
        } else {
            pathAndQuery(url)
        }
        val start = target.indexOf(prefix)
        if (start < 0) return null
        val rest = target.substring(start + prefix.length)
        val raw = if (suffix.isEmpty()) {
            val id = rest.takeWhile { it !in "/?#&" }
            val tail = rest.substring(id.length)
            // /video/123/extra is a different page, not the item;
            // only a trailing slash/query/fragment may follow.
            if (tail.isNotEmpty() && tail[0] != '?' && tail[0] != '#' &&
                !(tail[0] == '/' &&
                    (tail.length == 1 || tail[1] == '?' || tail[1] == '#'))
            ) {
                return null
            }
            id
        } else {
            val end = rest.indexOf(suffix)
            if (end <= 0) return null
            rest.substring(0, end)
        }
        if (raw.isEmpty() || raw.any { it == '/' }) return null
        return raw
    }

    fun pathAndQuery(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return url
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return if (uri.rawQuery.isNullOrEmpty()) path else "$path?${uri.rawQuery}"
    }

    fun lastPathSegment(url: String): String? {
        val path = pathAndQuery(url).substringBefore('?').trimEnd('/')
        val segment = path.substringAfterLast('/', "")
        return segment.takeIf { it.isNotEmpty() }
            ?.substringBefore('.')
            ?.takeIf { it.isNotEmpty() }
    }

    /** IDs become filename stems: keep them single-segment safe. */
    fun sanitizeId(raw: String): String? {
        val cleaned = raw.trim()
            .substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_', '-')
        return cleaned.takeIf { it.isNotEmpty() && it.length <= 128 }
    }
}

/** Filename rendering from the config template. Pure. */
object ScraperFilenames {

    /**
     * Renders `{id}`, `{page}`, `{name}` (config name) and adjusts
     * the extension to the actual media when [actualExtension] is
     * known — `{id}.mp4` saving an image becomes `{id}.jpg`, an HLS
     * remux stays `.mp4`, a `.ts` fallback is handled by the
     * download engine renaming at finalize time.
     */
    fun render(
        config: SiteConfig,
        itemId: String,
        page: Int,
        actualExtension: String?,
    ): String {
        var name = config.filenameTemplate.trim().ifEmpty { "{id}.mp4" }
            .replace("{id}", itemId)
            .replace("{page}", page.toString())
            .replace("{name}", config.name)
        name = Filenames.sanitize(name, fallback = itemId)
        if (!actualExtension.isNullOrBlank()) {
            name = Filenames.withExtension(name, actualExtension, replace = true)
        }
        return name
    }

    /** Extension implied by media kind/MIME/URL, for naming. */
    fun extensionFor(kind: MediaKind, mimeType: String?, url: String): String =
        when (kind) {
            MediaKind.HLS -> "mp4"
            MediaKind.DASH -> "mp4"
            else -> Filenames.extensionForMime(mimeType)
                ?: Filenames.extensionOf(Filenames.fromUrl(url).orEmpty())
                    .takeIf { it.isNotEmpty() }
                ?: when (kind) {
                    MediaKind.VIDEO_FILE -> "mp4"
                    MediaKind.AUDIO_FILE -> "mp3"
                    MediaKind.IMAGE -> "jpg"
                    MediaKind.SUBTITLE -> "vtt"
                    else -> "bin"
                }
        }
}

/** Config validation. Returns user-facing errors; empty = valid. */
object SiteConfigValidator {

    const val MAX_NAME_LENGTH = 80
    const val MAX_URL_LENGTH = 2048
    const val MAX_URL_LIST_LINES = 1000

    fun validate(config: SiteConfig): List<String> {
        val errors = mutableListOf<String>()
        if (config.name.isBlank()) errors += "Name is required"
        if (config.name.length > MAX_NAME_LENGTH) {
            errors += "Name is too long (max $MAX_NAME_LENGTH characters)"
        }
        when (config.listingMode) {
            ListingMode.PAGE_TEMPLATE -> {
                val template = config.listingTemplate.trim()
                if (!ItemMatcher.isHttpUrl(template)) {
                    errors += "Listing template must be an http(s) URL"
                }
                if (!template.contains("{page}")) {
                    errors += "Listing template must contain {page}"
                }
                if (template.length > MAX_URL_LENGTH) {
                    errors += "Listing template is too long"
                }
                if (config.startPage < 0) errors += "Start page cannot be negative"
            }
            ListingMode.NEXT_LINK -> {
                if (!ItemMatcher.isHttpUrl(config.startUrl.trim())) {
                    errors += "Start URL must be an http(s) URL"
                }
            }
            ListingMode.ID_RANGE -> {
                val template = config.startUrl.trim()
                if (!ItemMatcher.isHttpUrl(template) || !template.contains("{id}")) {
                    errors += "Item template must be an http(s) URL containing {id}"
                }
                if (config.idRangeStart < 0) errors += "ID range start cannot be negative"
                if (config.idRangeEnd != 0L && config.idRangeEnd < config.idRangeStart) {
                    errors += "ID range end is before its start"
                }
            }
            ListingMode.URL_LIST -> {
                val urls = config.urlList()
                if (urls.isEmpty()) errors += "URL list is empty"
                if (urls.size > MAX_URL_LIST_LINES) {
                    errors += "URL list has too many lines (max $MAX_URL_LIST_LINES)"
                }
                if (urls.any { !ItemMatcher.isHttpUrl(it) || it.length > MAX_URL_LENGTH }) {
                    errors += "Every URL list line must be an http(s) URL"
                }
            }
        }
        if (config.itemPattern.length > MAX_URL_LENGTH) {
            errors += "Item pattern is too long"
        }
        SafeRegex.validate(config.itemRegex.trim())?.let {
            errors += "Item regex: $it"
        }
        if (config.mediaRule == MediaRule.URL_PATTERN) {
            if (config.mediaUrlPattern.isBlank()) {
                errors += "Media URL pattern is required for that media rule"
            }
            SafeRegex.validate(config.mediaUrlPattern.trim())?.let {
                errors += "Media URL pattern: $it"
            }
        }
        if (config.mediaRule == MediaRule.SELECTOR &&
            config.mediaSelector.isBlank()
        ) {
            errors += "Media selector is required for that media rule"
        }
        listOf(
            config.itemSelector,
            config.nextLinkSelector,
            config.mediaSelector,
        ).forEach { selector ->
            if (selector.length > 512) errors += "A selector is too long"
            if (selector.any { it == '<' || it == '>' }) {
                errors += "Selectors must not contain angle brackets"
            }
        }
        if (config.allowedKinds.isEmpty()) {
            errors += "Allow at least one media kind"
        }
        if (!config.filenameTemplate.contains("{id}")) {
            errors += "Filename template must contain {id} so files dedupe"
        }
        if (config.filenameTemplate.any { it == '/' || it == '\\' }) {
            errors += "Filename template must be a file name, not a path"
        }
        if (config.inaccessibleTimeoutSec !in 3..300) {
            errors += "Inaccessible timeout must be 3–300 seconds"
        }
        if (config.rotateEverySuccesses !in 0..1000) {
            errors += "Identity rotation must be 0 (never) to 1000"
        }
        if (config.delayBetweenItemsSec !in 0..3600) {
            errors += "Delay between items must be 0–3600 seconds"
        }
        return errors
    }
}
