package com.makoa.browser.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityLevelTest {

    @Test
    fun `standard allows javascript everywhere`() {
        assertTrue(SecurityLevel.STANDARD.javascriptAllowed("http://example.com/"))
        assertTrue(SecurityLevel.STANDARD.javascriptAllowed("https://example.com/"))
        assertFalse(SecurityLevel.STANDARD.mediaTapToPlay)
    }

    @Test
    fun `safer blocks javascript on http clearnet only`() {
        assertFalse(SecurityLevel.SAFER.javascriptAllowed("http://example.com/"))
        assertTrue(SecurityLevel.SAFER.javascriptAllowed("https://example.com/"))
        // Onion services are secure-context; JS allowed at Safer.
        assertTrue(
            SecurityLevel.SAFER.javascriptAllowed(
                "http://exampleexampleexampleexampleexampleexampleexampleexample.onion/",
            ),
        )
        assertTrue(SecurityLevel.SAFER.mediaTapToPlay)
        assertFalse(SecurityLevel.SAFER.downloadableFonts)
    }

    @Test
    fun `safest blocks javascript on all web pages`() {
        assertFalse(SecurityLevel.SAFEST.javascriptAllowed("https://example.com/"))
        assertFalse(
            SecurityLevel.SAFEST.javascriptAllowed("http://example.onion/"),
        )
        assertTrue(SecurityLevel.SAFEST.javascriptAllowed("about:blank"))
        assertTrue(SecurityLevel.SAFEST.svgDisabled)
    }

    @Test
    fun `fromId falls back to standard`() {
        assertEquals(SecurityLevel.SAFER, SecurityLevel.fromId("safer"))
        assertEquals(SecurityLevel.STANDARD, SecurityLevel.fromId(null))
        assertEquals(SecurityLevel.STANDARD, SecurityLevel.fromId("bogus"))
    }
}
