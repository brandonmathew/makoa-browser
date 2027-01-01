package com.makoa.browser.scraper

import java.net.URI

/** One anchor found on a page (extension or background parser). */
data class PageLink(
    val url: String,
    val text: String = "",
    val rel: String = "",
    val className: String = "",
    val elementId: String = "",
)

/** What page collection returns: links + identity of the page. */
data class PageSnapshot(
    val url: String,
    val title: String = "",
    val links: List<PageLink> = emptyList(),
    /** Media element URLs (video/audio/img/source/track src). */
    val mediaUrls: List<String> = emptyList(),
    /** URLs matched by the config media selector, when one was set. */
    val selectorMediaUrls: List<String> = emptyList(),
)

/** A proposed config plus the evidence behind it, for review UI. */
data class AutoDetectProposal(
    val config: SiteConfig,
    val itemClusterSize: Int,
    val sampleItemIds: List<String>,
    val paginationDescription: String,
    val notes: List<String>,
)

/**
 * Auto-detect: cluster a listing page's links by URL shape so item
 * links (`/video/<number>`) stand out from nav/footer links, and
 * spot pagination (`/page/<n>`, `?page=<n>`, rel=next / "Next").
 * Pure and unit-tested on fixture snapshots; the review screen lets
 * the user tweak everything before saving.
 */
object AutoDetect {

    /**
     * URL shape with variable segments generalized: numeric and
     * long-hex/UUID-ish path segments and query values become
     * placeholders, e.g. `/video/382985` -> `/video/{id}`,
     * `/list?page=2` -> `/list?page={page}`.
     */
    fun shapeOf(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        val segments = (uri.rawPath ?: "/").split('/')
            .map { segment ->
                when {
                    segment.isEmpty() -> segment
                    isVariableSegment(segment) -> "{id}"
                    else -> segment
                }
            }
        var shape = host + segments.joinToString("/")
        val query = uri.rawQuery
        if (!query.isNullOrEmpty()) {
            val pairs = query.split('&').map { pair ->
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                if (isVariableSegment(value)) "$key={id}" else pair
            }
            shape += "?" + pairs.joinToString("&")
        }
        return shape
    }

    fun isVariableSegment(segment: String): Boolean {
        if (segment.isEmpty()) return false
        if (segment.all { it.isDigit() }) return true
        // UUID / long hex / long mixed token: IDs, not words.
        if (segment.length >= 16 &&
            segment.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
            segment.any { it.isDigit() }
        ) {
            return true
        }
        return false
    }

    private data class Cluster(
        val shape: String,
        val links: List<PageLink>,
    )

    private fun clusters(links: List<PageLink>): List<Cluster> =
        links
            .filter { ItemMatcher.isHttpUrl(it.url) }
            .groupBy { shapeOf(it.url) }
            .entries
            .mapNotNull { (shape, group) ->
                if (shape == null) null else Cluster(shape, group)
            }
            // Item clusters repeat with distinct IDs; nav repeats the
            // exact same URL. Rank by distinct URLs, then size.
            .sortedWith(
                compareByDescending<Cluster> {
                    it.links.map { link -> link.url }.distinct().size
                }.thenByDescending { it.links.size },
            )

    /** Pagination evidence from the page URL + its links. */
    data class Pagination(
        val template: String?,
        val currentPage: Int?,
        val nextUrl: String?,
        val description: String,
    )

    fun detectPagination(snapshot: PageSnapshot): Pagination {
        val next = findNextLink(snapshot)
        val pageInUrl = pageNumberIn(snapshot.url)
        if (pageInUrl != null) {
            val (number, template) = pageInUrl
            return Pagination(
                template = template,
                currentPage = number,
                nextUrl = next?.url,
                description = "Page number in listing URL",
            )
        }
        // A link that looks like the next page of this listing.
        val nextPageLink = snapshot.links.firstOrNull { link ->
            val found = pageNumberIn(link.url)
            found != null && sameListingShape(snapshot.url, link.url)
        }
        if (nextPageLink != null) {
            val (number, template) = pageNumberIn(nextPageLink.url)!!
            return Pagination(
                template = template,
                currentPage = (number - 1).coerceAtLeast(1),
                nextUrl = next?.url ?: nextPageLink.url,
                description = "Page number in pagination links",
            )
        }
        if (next != null) {
            return Pagination(
                template = null,
                currentPage = null,
                nextUrl = next.url,
                description = "Next link on page",
            )
        }
        return Pagination(null, null, null, "No pagination detected")
    }

    /** (pageNumber, templateWith{page}) when the URL carries one. */
    fun pageNumberIn(url: String): Pair<Int, String>? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val path = uri.rawPath ?: ""
        // /page/2, /pages/2, /p/2
        val pathMatch = Regex("""(?i)(/(?:page|pages|p)/)(\d+)(?=/|$)""")
            .find(path)
        if (pathMatch != null) {
            val number = pathMatch.groupValues[2].toIntOrNull() ?: return null
            val templatePath = path.replaceRange(
                pathMatch.range,
                pathMatch.groupValues[1] + "{page}",
            )
            return number to rebuild(uri, templatePath, uri.rawQuery)
        }
        // ?page=2 / ?p=2 / ?pg=2
        val query = uri.rawQuery ?: return null
        val queryMatch = Regex("""(?i)(^|&)(page|p|pg)=(\d+)(?=&|$)""")
            .find(query)
        if (queryMatch != null) {
            val number = queryMatch.groupValues[3].toIntOrNull() ?: return null
            val templateQuery = query.replaceRange(
                queryMatch.range,
                queryMatch.groupValues[1] + queryMatch.groupValues[2] + "={page}",
            )
            return number to rebuild(uri, path, templateQuery)
        }
        return null
    }

    private fun rebuild(uri: URI, path: String, query: String?): String =
        buildString {
            append(uri.scheme).append("://").append(uri.rawAuthority)
            append(path)
            if (!query.isNullOrEmpty()) append('?').append(query)
        }

    private fun sameListingShape(a: String, b: String): Boolean {
        val shapeA = pageNumberIn(a)?.second ?: a
        val shapeB = pageNumberIn(b)?.second ?: b
        return shapeA == shapeB
    }

    fun findNextLink(snapshot: PageSnapshot): PageLink? {
        val candidates = snapshot.links.filter { ItemMatcher.isHttpUrl(it.url) }
        return candidates.firstOrNull {
            it.rel.split(' ').any { token -> token.equals("next", true) }
        } ?: candidates.firstOrNull {
            val text = it.text.trim().lowercase()
            text == "next" || text == "next page" || text == "›" ||
                text == "»" || text == ">"
        } ?: candidates.firstOrNull {
            it.className.lowercase().contains("next") ||
                it.elementId.lowercase().contains("next")
        }
    }

    /**
     * Proposes a config from a listing-page snapshot. The item
     * cluster is the largest distinct-URL cluster whose shape has a
     * variable segment and is not the pagination shape itself.
     */
    fun propose(snapshot: PageSnapshot): AutoDetectProposal {
        val notes = mutableListOf<String>()
        val pagination = detectPagination(snapshot)
        val paginationShape = pagination.template?.let { shapeOf(it) }

        val itemCluster = clusters(snapshot.links).firstOrNull { cluster ->
            cluster.shape.contains("{id}") &&
                cluster.shape != paginationShape &&
                cluster.links.map { it.url }.distinct().size >= 2
        }

        val host = runCatching { URI(snapshot.url).host }.getOrNull()
            ?.removeSuffix(".onion")
            ?.replaceFirstChar { it.uppercase() }
            ?: "Site"

        var config = SiteConfig(name = "$host listing")
        if (pagination.template != null) {
            config = config.copy(
                listingMode = ListingMode.PAGE_TEMPLATE,
                listingTemplate = pagination.template,
                startPage = pagination.currentPage ?: 1,
            )
        } else if (pagination.nextUrl != null) {
            config = config.copy(
                listingMode = ListingMode.NEXT_LINK,
                startUrl = snapshot.url,
            )
            notes += "No page-number pattern found; using next-link mode. " +
                "Check the next link is the listing's, not an item's."
        } else {
            config = config.copy(
                listingMode = ListingMode.NEXT_LINK,
                startUrl = snapshot.url,
            )
            notes += "No pagination detected; the crawl will stop after " +
                "this listing unless you add a template or next link."
        }

        val sampleIds = mutableListOf<String>()
        if (itemCluster != null) {
            // Shape is host + path; item pattern is the path part.
            val pathPattern = itemCluster.shape.substringAfter('/', "/")
                .let { if (it.startsWith("/")) it else "/$it" }
                .substringBefore('?')
            config = config.copy(itemPattern = pathPattern)
            val probe = config
            itemCluster.links.forEach { link ->
                ItemMatcher.extractId(probe, link.url)?.let { id ->
                    if (id !in sampleIds && sampleIds.size < 5) sampleIds += id
                }
            }
        } else {
            notes += "No repeating item-link pattern found. Set the item " +
                "pattern or selector manually."
        }

        return AutoDetectProposal(
            config = config,
            itemClusterSize = itemCluster?.links
                ?.map { it.url }?.distinct()?.size ?: 0,
            sampleItemIds = sampleIds,
            paginationDescription = pagination.description,
            notes = notes,
        )
    }
}
