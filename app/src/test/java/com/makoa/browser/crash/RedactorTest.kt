package com.makoa.browser.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactorTest {

    @Test
    fun `redacts http and https urls`() {
        val input = "Failed to load https://example.com/private/page?id=42 and http://a.b/c"
        val output = Redactor.redact(input)
        assertFalse(output.contains("example.com"))
        assertFalse(output.contains("a.b"))
        assertTrue(output.contains("[url]"))
    }

    @Test
    fun `redacts onion addresses with and without scheme`() {
        val onion = "abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwxyz234567abcd.onion"
        val output = Redactor.redact("GET http://$onion/video/1 and $onion/page/2")
        assertFalse(output.contains(".onion"))
        assertFalse(output.contains("abcdefghij"))
    }

    @Test
    fun `redacts www hosts and emails`() {
        val output = Redactor.redact("see www.example.com/x or mail someone@example.org")
        assertFalse(output.contains("example.com"))
        assertFalse(output.contains("someone@"))
    }

    @Test
    fun `redacts long opaque tokens`() {
        val token = "A".repeat(64)
        val output = Redactor.redact("token=$token end")
        assertFalse(output.contains(token))
        assertTrue(output.contains("[token:64]"))
    }

    @Test
    fun `keeps stack trace frames intact`() {
        val trace = "java.lang.IllegalStateException: boom\n" +
            "\tat com.makoa.browser.MainActivity.onCreate(MainActivity.kt:42)"
        assertEquals(trace, Redactor.redact(trace))
    }
}
