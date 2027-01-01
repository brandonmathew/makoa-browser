package com.makoa.browser.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsStateTest {

    @Test
    fun `starts with one blank active tab`() {
        val state = TabsState()
        assertEquals(1, state.tabs.size)
        assertEquals(state.tabs[0].id, state.activeTabId)
        assertEquals("New tab", state.activeTab.displayTitle)
    }

    @Test
    fun `new tab becomes active with unique id`() {
        val state = TabsState().newTab().newTab()
        assertEquals(3, state.tabs.size)
        assertEquals(state.tabs.last().id, state.activeTabId)
        assertEquals(3, state.tabs.map { it.id }.distinct().size)
    }

    @Test
    fun `select unknown tab is a no-op`() {
        val state = TabsState().newTab()
        assertEquals(state, state.selectTab(9999L))
    }

    @Test
    fun `closing active tab activates neighbor`() {
        var state = TabsState().newTab().newTab()
        val middle = state.tabs[1].id
        state = state.selectTab(middle).closeTab(middle)
        assertEquals(2, state.tabs.size)
        assertTrue(state.tabs.any { it.id == state.activeTabId })
    }

    @Test
    fun `closing last tab resets to fresh blank tab`() {
        val state = TabsState()
        val closed = state.closeTab(state.activeTabId)
        assertEquals(1, closed.tabs.size)
        assertEquals("about:blank", closed.activeTab.url)
        assertTrue(closed.activeTab.id != state.activeTabId)
    }

    @Test
    fun `reset all discards every tab`() {
        val state = TabsState().newTab("https://example.com/").newTab()
        val reset = state.resetAll()
        assertEquals(1, reset.tabs.size)
        assertEquals("about:blank", reset.activeTab.url)
    }

    @Test
    fun `display title falls back to host`() {
        val tab = TabState(id = 1, url = "https://example.com/path")
        assertEquals("example.com", tab.displayTitle)
        assertEquals(
            "Title",
            tab.copy(title = "Title").displayTitle,
        )
    }
}
