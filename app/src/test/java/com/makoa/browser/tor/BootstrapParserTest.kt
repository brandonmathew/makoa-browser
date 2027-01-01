package com.makoa.browser.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BootstrapParserTest {

    @Test
    fun `parses progress and summary`() {
        val info = "250-status/bootstrap-phase=NOTICE BOOTSTRAP PROGRESS=85 " +
            "TAG=circuit_create SUMMARY=\"Establishing a Tor circuit\""
        val parsed = BootstrapParser.parse(info)
        assertEquals(85, parsed?.percent)
        assertEquals("Establishing a Tor circuit", parsed?.summary)
    }

    @Test
    fun `clamps progress`() {
        assertEquals(100, BootstrapParser.parse("PROGRESS=140")?.percent)
    }

    @Test
    fun `null and garbage yield null`() {
        assertNull(BootstrapParser.parse(null))
        assertNull(BootstrapParser.parse("no progress here"))
    }
}
