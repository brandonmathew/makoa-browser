package com.makoa.browser

import com.makoa.browser.crash.Redactor
import com.makoa.browser.downloads.TorHttpClient
import com.makoa.browser.search.SearchEngine
import com.makoa.browser.tor.TorConfig
import com.makoa.browser.tor.TorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 5 leak/fail-closed audit regressions. */
class Phase5AuditTest {

    @Test
    fun `non-web schemes in address bar become searches, never handoffs`() {
        for (input in listOf(
            "tel:+18085550100",
            "mailto:someone@example.com",
            "intent://scan#Intent;scheme=zxing;end",
            "file:///sdcard/secret.txt",
            "market://details?id=com.example",
            "about:config",
            "javascript:alert(1)",
            "data:text/html,hi",
        )) {
            val resolved = SearchEngine.resolve(input)
            assertTrue(
                "$input resolved to $resolved",
                resolved.startsWith("https://duckduckgo.com/?q="),
            )
        }
        assertEquals(
            "https://example.com",
            SearchEngine.resolve("https://example.com"),
        )
        assertEquals("about:blank", SearchEngine.resolve("about:blank"))
    }

    @Test
    fun `tor ready requires the pinned socks port`() {
        assertTrue(TorState.On(TorConfig.SOCKS_PORT).isReady)
        assertFalse(TorState.On(9050).isReady)
        assertFalse(TorState.On(-1).isReady)
        assertFalse(TorState.Starting(99).isReady)
        assertFalse(TorState.Error("x").isReady)
        assertFalse(TorState.Off.isReady)
    }

    @Test
    fun `redirect strips credential headers cross-origin and on downgrade`() {
        val client = TorHttpClient(isTorReady = { false })
        val headers = mapOf(
            "Authorization" to "Bearer secret",
            "Cookie" to "session=secret",
            "X-Custom" to "kept",
        )
        val cross = client.redirectHeaders(
            "https://a.example.com/x",
            "https://b.example.com/y",
            headers,
        )
        assertEquals(mapOf("X-Custom" to "kept"), cross)

        val downgrade = client.redirectHeaders(
            "https://a.example.com/x",
            "http://a.example.com/y",
            headers,
        )
        assertEquals(mapOf("X-Custom" to "kept"), downgrade)

        val same = client.redirectHeaders(
            "https://a.example.com/x",
            "https://a.example.com/y",
            headers,
        )
        assertEquals(headers, same)
    }

    @Test
    fun `redactor covers bare hosts, ips, credentials, bridge lines`() {
        val out = Redactor.redact(
            "fetch example.com/private/page from 192.0.2.10:8080/x " +
                "as user:hunter2@host.example " +
                "via obfs4 192.0.2.1:443 FINGERPRINT cert=abc",
        )
        assertFalse(out.contains("example.com/private"))
        assertFalse(out.contains("192.0.2.10"))
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("cert=abc"))
        assertFalse(out.contains("FINGERPRINT"))
    }

    @Test
    fun `redactor keeps ordinary prose and class names`() {
        val text = "Tor bootstrap failed in " +
            "com.makoa.browser.tor.TorController.start " +
            "after 45 percent; retrying bridges"
        assertEquals(text, Redactor.redact(text))
    }
}
