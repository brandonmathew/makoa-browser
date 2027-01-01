package com.makoa.browser.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineTest {

    @Test
    fun `clearnet host gets https`() {
        assertEquals("https://example.com/page", SearchEngine.resolve("example.com/page"))
    }

    @Test
    fun `onion host gets http`() {
        assertEquals(
            "http://exampleexampleexampleexampleexampleexampleexampleexampleexample.onion/page/2",
            SearchEngine.resolve(
                "exampleexampleexampleexampleexampleexampleexampleexampleexample.onion/page/2",
            ),
        )
    }

    @Test
    fun `plain words become a duckduckgo search`() {
        val resolved = SearchEngine.resolve("tor browser android")
        assertTrue(resolved.startsWith("https://duckduckgo.com/?q="))
        assertTrue(resolved.contains("tor+browser+android"))
    }

    @Test
    fun `existing scheme and about are preserved`() {
        assertEquals("https://example.com", SearchEngine.resolve("https://example.com"))
        assertEquals("about:blank", SearchEngine.resolve("about:blank"))
        assertEquals("about:blank", SearchEngine.resolve("   "))
    }
}
