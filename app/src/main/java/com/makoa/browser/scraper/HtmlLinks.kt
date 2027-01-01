package com.makoa.browser.scraper

import java.net.URI

/**
 * Minimal HTML anchor/media extraction for background-fetch mode
 * and dry runs. This is deliberately not a browser: it reads the
 * HTML the server sent, so JS-rendered listings/items will look
 * empty here — the UI labels that limitation and visible-tab mode
 * (real Gecko + extension collection) is the default.
 *
 * Selector support is a common subset: `tag`, `.class`, `#id`,
 * `tag.class`, `tag#id`, `[attr]`, `[attr=value]`, `[attr*=value]`,
 * and descendant combinators (`div.list a.item`). The visible-tab
 * path uses the page's real querySelectorAll instead.
 */
object HtmlLinks {

    private val anchorRegex = Regex(
        """<a\b([^>]*)>(.*?)</a\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val mediaRegex = Regex(
        """<(video|audio|img|source|track)\b([^>]*)>""",
        RegexOption.IGNORE_CASE,
    )
    private val attrRegex = Regex(
        """([a-zA-Z][a-zA-Z0-9_-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""",
    )
    private val tagStripRegex = Regex("""<[^>]*>""")
    private val titleRegex = Regex(
        """<title[^>]*>(.*?)</title\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    const val MAX_HTML_CHARS = 4 * 1024 * 1024
    const val MAX_LINKS = 2000

    fun parse(html: String, baseUrl: String): PageSnapshot {
        val capped = html.take(MAX_HTML_CHARS)
        val links = mutableListOf<PageLink>()
        for (match in anchorRegex.findAll(capped)) {
            if (links.size >= MAX_LINKS) break
            val attrs = parseAttrs(match.groupValues[1])
            val href = attrs["href"]?.let { decodeEntities(it) } ?: continue
            val absolute = resolve(baseUrl, href) ?: continue
            links += PageLink(
                url = absolute,
                text = decodeEntities(
                    tagStripRegex.replace(match.groupValues[2], " "),
                ).replace(Regex("\\s+"), " ").trim().take(200),
                rel = attrs["rel"].orEmpty(),
                className = attrs["class"].orEmpty(),
                elementId = attrs["id"].orEmpty(),
            )
        }
        val media = mutableListOf<String>()
        for (match in mediaRegex.findAll(capped)) {
            val attrs = parseAttrs(match.groupValues[2])
            val src = attrs["src"] ?: attrs["data-src"] ?: continue
            resolve(baseUrl, decodeEntities(src))?.let { media += it }
        }
        val title = titleRegex.find(capped)?.groupValues?.get(1)
            ?.let { decodeEntities(tagStripRegex.replace(it, " ")) }
            ?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return PageSnapshot(
            url = baseUrl,
            title = title,
            links = links,
            mediaUrls = media.distinct(),
        )
    }

    fun resolve(baseUrl: String, href: String): String? {
        val trimmed = href.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("#") ||
            trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("mailto:", ignoreCase = true) ||
            trimmed.startsWith("tel:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            return null
        }
        val resolved = runCatching {
            URI(baseUrl).resolve(trimmed).toString()
        }.getOrNull() ?: return null
        val noFragment = resolved.substringBefore('#')
        return noFragment.takeIf { ItemMatcher.isHttpUrl(it) }
    }

    fun parseAttrs(raw: String): Map<String, String> {
        val attrs = mutableMapOf<String, String>()
        for (match in attrRegex.findAll(raw)) {
            val name = match.groupValues[1].lowercase()
            val value = match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }
            attrs[name] = value
        }
        return attrs
    }

    fun decodeEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
}

/** One element as the selector subset sees it. */
data class HtmlElement(
    val tag: String,
    val attrs: Map<String, String>,
    /** Ancestor descriptors, outermost first (tag/class/id only). */
    val ancestors: List<HtmlElement> = emptyList(),
) {
    val className: String get() = attrs["class"].orEmpty()
    val elementId: String get() = attrs["id"].orEmpty()
}

/**
 * CSS selector subset matcher (see [HtmlLinks]). Pure; used by
 * background-fetch collection. Visible-tab collection delegates to
 * the page's querySelectorAll, which supports full CSS.
 */
object SelectorSubset {

    fun isSupported(selector: String): Boolean {
        val trimmed = selector.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it in ":+~|," }) return false
        return trimmed.split(Regex("\\s+")).all { part ->
            part.isNotEmpty() && parseSimple(part) != null
        }
    }

    fun matches(selector: String, element: HtmlElement): Boolean {
        val parts = selector.trim().split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        if (!matchesSimple(parts.last(), element)) return false
        // Descendant combinators: earlier parts must match ancestors
        // in order (not necessarily adjacent).
        var ancestorIndex = 0
        for (part in parts.dropLast(1)) {
            var found = false
            while (ancestorIndex < element.ancestors.size) {
                if (matchesSimple(part, element.ancestors[ancestorIndex])) {
                    found = true
                    ancestorIndex++
                    break
                }
                ancestorIndex++
            }
            if (!found) return false
        }
        return true
    }

    private data class Simple(
        val tag: String?,
        val id: String?,
        val classes: List<String>,
        val attrName: String?,
        val attrOp: String?,
        val attrValue: String?,
    )

    private fun parseSimple(part: String): Simple? {
        var rest = part
        var attrName: String? = null
        var attrOp: String? = null
        var attrValue: String? = null
        val bracket = rest.indexOf('[')
        if (bracket >= 0) {
            if (!rest.endsWith("]")) return null
            val inside = rest.substring(bracket + 1, rest.length - 1)
            rest = rest.substring(0, bracket)
            val match = Regex(
                """^([a-zA-Z][a-zA-Z0-9_-]*)(\*?=)?(?:"([^"]*)"|'([^']*)'|([^\]]*))?$""",
            ).find(inside) ?: return null
            attrName = match.groupValues[1].lowercase()
            attrOp = match.groupValues[2].takeIf { it.isNotEmpty() }
            attrValue = match.groupValues[3].ifEmpty {
                match.groupValues[4].ifEmpty { match.groupValues[5] }
            }.takeIf { attrOp != null }
        }
        var id: String? = null
        val classes = mutableListOf<String>()
        var tag: String? = null
        val tokenRegex = Regex("""([.#]?)([a-zA-Z0-9_-]+|\*)""")
        var consumed = 0
        for (match in tokenRegex.findAll(rest)) {
            if (match.range.first != consumed) return null
            consumed = match.range.last + 1
            val prefix = match.groupValues[1]
            val value = match.groupValues[2]
            when (prefix) {
                "#" -> id = value
                "." -> classes += value
                else -> {
                    if (tag != null) return null
                    tag = value.lowercase()
                }
            }
        }
        if (consumed != rest.length) return null
        if (tag == null && id == null && classes.isEmpty() && attrName == null) {
            return null
        }
        return Simple(tag, id, classes, attrName, attrOp, attrValue)
    }

    private fun matchesSimple(part: String, element: HtmlElement): Boolean {
        val simple = parseSimple(part) ?: return false
        if (simple.tag != null && simple.tag != "*" &&
            !element.tag.equals(simple.tag, ignoreCase = true)
        ) {
            return false
        }
        if (simple.id != null && element.elementId != simple.id) return false
        val elementClasses = element.className.split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (!elementClasses.containsAll(simple.classes)) return false
        if (simple.attrName != null) {
            val value = element.attrs[simple.attrName] ?: return false
            when (simple.attrOp) {
                "=" -> if (value != simple.attrValue) return false
                "*=" -> if (simple.attrValue == null ||
                    !value.contains(simple.attrValue)
                ) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Filters snapshot links by selector. Snapshot links carry only
     * class/id/rel, so ancestor (descendant) parts cannot be checked
     * here — background collection parses elements with ancestors
     * via [filterAnchors]; this is the snapshot-level fallback.
     */
    fun linkMatches(selector: String, link: PageLink): Boolean =
        matches(
            selector,
            HtmlElement(
                tag = "a",
                attrs = mapOf(
                    "href" to link.url,
                    "class" to link.className,
                    "id" to link.elementId,
                    "rel" to link.rel,
                ),
            ),
        )

    /** Anchor extraction with ancestor tracking, selector-filtered. */
    fun filterAnchors(
        html: String,
        baseUrl: String,
        selector: String,
    ): List<PageLink> {
        val capped = html.take(HtmlLinks.MAX_HTML_CHARS)
        val tagRegex = Regex(
            """<(/?)([a-zA-Z][a-zA-Z0-9]*)\b([^>]*?)(/?)>""",
        )
        val stack = mutableListOf<HtmlElement>()
        val results = mutableListOf<PageLink>()
        val voidTags = setOf(
            "img", "br", "hr", "input", "meta", "link", "source",
            "track", "area", "base", "col", "embed", "wbr",
        )
        for (match in tagRegex.findAll(capped)) {
            val closing = match.groupValues[1] == "/"
            val tag = match.groupValues[2].lowercase()
            val selfClosing = match.groupValues[4] == "/" || tag in voidTags
            if (closing) {
                val index = stack.indexOfLast { it.tag == tag }
                if (index >= 0) {
                    while (stack.size > index) stack.removeAt(stack.lastIndex)
                }
                continue
            }
            val attrs = HtmlLinks.parseAttrs(match.groupValues[3])
            val element = HtmlElement(tag, attrs, stack.toList())
            if (tag == "a" && results.size < HtmlLinks.MAX_LINKS) {
                val href = attrs["href"]?.let { HtmlLinks.decodeEntities(it) }
                val absolute = href?.let { HtmlLinks.resolve(baseUrl, it) }
                if (absolute != null && matches(selector, element)) {
                    results += PageLink(
                        url = absolute,
                        rel = attrs["rel"].orEmpty(),
                        className = attrs["class"].orEmpty(),
                        elementId = attrs["id"].orEmpty(),
                    )
                }
            }
            if (!selfClosing) stack += element
        }
        return results
    }

    /** Media element URLs matching [selector] (src/href/data-src). */
    fun filterMedia(
        html: String,
        baseUrl: String,
        selector: String,
    ): List<String> {
        val capped = html.take(HtmlLinks.MAX_HTML_CHARS)
        val tagRegex = Regex(
            """<([a-zA-Z][a-zA-Z0-9]*)\b([^>]*?)/?>""",
        )
        val results = mutableListOf<String>()
        for (match in tagRegex.findAll(capped)) {
            val tag = match.groupValues[1].lowercase()
            val attrs = HtmlLinks.parseAttrs(match.groupValues[2])
            val element = HtmlElement(tag, attrs)
            if (!matches(selector, element)) continue
            val src = attrs["src"] ?: attrs["href"] ?: attrs["data-src"]
                ?: continue
            HtmlLinks.resolve(baseUrl, HtmlLinks.decodeEntities(src))
                ?.let { results += it }
        }
        return results.distinct()
    }
}
