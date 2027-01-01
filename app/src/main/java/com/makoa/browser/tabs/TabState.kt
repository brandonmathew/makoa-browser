package com.makoa.browser.tabs

import com.makoa.browser.media.DetectedMedia

/** One tab's UI state. The GeckoSession lives in GeckoEngine. */
data class TabState(
    val id: Long,
    val url: String = "about:blank",
    val title: String = "",
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val desktopMode: Boolean = false,
    val detectedMedia: List<DetectedMedia> = emptyList(),
    val lastError: String? = null,
    val findCurrent: Int = 0,
    val findTotal: Int = 0,
    val findFound: Boolean? = null,
) {
    val isLoading: Boolean get() = progress in 1..99

    /** Display title: page title, else host, else "New tab". */
    val displayTitle: String
        get() = title.trim().ifEmpty {
            if (url == "about:blank") {
                "New tab"
            } else {
                url.substringAfter("://", url)
                    .substringBefore('/').substringBefore(':')
                    .ifEmpty { "New tab" }
            }
        }
}

/**
 * Pure tab-list transitions, unit-tested without Gecko/Android.
 * Invariant: there is always at least one tab, and [activeTabId]
 * always refers to an existing tab.
 */
data class TabsState(
    val tabs: List<TabState> = listOf(TabState(id = 1L)),
    val activeTabId: Long = 1L,
    val nextTabId: Long = 2L,
) {
    val activeTab: TabState
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.first()

    fun newTab(url: String = "about:blank"): TabsState {
        val tab = TabState(id = nextTabId, url = url)
        return copy(
            tabs = tabs + tab,
            activeTabId = tab.id,
            nextTabId = nextTabId + 1,
        )
    }

    /** New tab behind the active one (GM_openInTab active=false). */
    fun newBackgroundTab(url: String): TabsState = copy(
        tabs = tabs + TabState(id = nextTabId, url = url),
        nextTabId = nextTabId + 1,
    )

    fun selectTab(id: Long): TabsState =
        if (tabs.any { it.id == id }) copy(activeTabId = id) else this

    /** Closing the last tab resets it to a fresh blank tab. */
    fun closeTab(id: Long): TabsState {
        if (tabs.none { it.id == id }) return this
        if (tabs.size == 1) {
            val fresh = TabState(id = nextTabId)
            return copy(
                tabs = listOf(fresh),
                activeTabId = fresh.id,
                nextTabId = nextTabId + 1,
            )
        }
        val index = tabs.indexOfFirst { it.id == id }
        val remaining = tabs.filterNot { it.id == id }
        val newActive = if (activeTabId == id) {
            remaining[minOf(index, remaining.lastIndex)].id
        } else {
            activeTabId
        }
        return copy(tabs = remaining, activeTabId = newActive)
    }

    fun updateTab(id: Long, transform: (TabState) -> TabState): TabsState =
        copy(tabs = tabs.map { if (it.id == id) transform(it) else it })

    /** New identity: every tab is discarded, one fresh tab remains. */
    fun resetAll(): TabsState {
        val fresh = TabState(id = nextTabId)
        return TabsState(
            tabs = listOf(fresh),
            activeTabId = fresh.id,
            nextTabId = nextTabId + 1,
        )
    }
}
