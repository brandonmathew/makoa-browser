package com.makoa.browser.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeConfigTest {

    // 40 hex chars.
    private val fingerprint = "0123456789ABCDEF0123456789ABCDEF01234567"
    private val fingerprint2 = "FEDCBA9876543210FEDCBA9876543210FEDCBA98"

    private val obfs4Line =
        "obfs4 192.0.2.1:443 $fingerprint " +
            "cert=abcDEF0123+/xyzABC0123+/xyzABC0123+/xyzABC0123+/xyzABC0123+/xyzAB " +
            "iat-mode=0"

    private val snowflakeLine =
        "snowflake 192.0.2.3:80 $fingerprint2 " +
            "fingerprint=$fingerprint2 " +
            "url=https://snowflake-broker.example/ " +
            "fronts=cdn.example.com,cdn2.example.com " +
            "ice=stun:stun.example.com:3478"

    @Test
    fun `plain bridge parses`() {
        val result = BridgeParser.parse("192.0.2.10:9001 $fingerprint")
        assertTrue(result.isValid)
        assertEquals(1, result.lines.size)
        val line = result.lines[0]
        assertNull(line.transport)
        assertTrue(line.isPlain)
        assertEquals("192.0.2.10:9001", line.address)
        assertEquals(fingerprint, line.fingerprint)
        assertTrue(line.params.isEmpty())
        assertEquals("Bridge 192.0.2.10:9001 $fingerprint", line.torrcLine())
        assertTrue(result.transportsNeeded.isEmpty())
    }

    @Test
    fun `plain bridge without fingerprint parses`() {
        val result = BridgeParser.parse("bridge.example.com:443")
        assertTrue(result.isValid)
        assertNull(result.lines[0].fingerprint)
        assertEquals("Bridge bridge.example.com:443", result.lines[0].torrcLine())
    }

    @Test
    fun `obfs4 with cert and iat-mode params parses`() {
        val result = BridgeParser.parse(obfs4Line)
        assertTrue(result.errors.toString(), result.isValid)
        val line = result.lines.single()
        assertEquals("obfs4", line.transport)
        assertFalse(line.isPlain)
        assertEquals("192.0.2.1:443", line.address)
        assertEquals(fingerprint, line.fingerprint)
        assertEquals("0", line.params["iat-mode"])
        assertTrue(line.params.getValue("cert").startsWith("abcDEF0123"))
        assertEquals("Bridge $obfs4Line", line.torrcLine())
        assertEquals(setOf("obfs4"), result.transportsNeeded)
    }

    @Test
    fun `snowflake with url fronts ice params parses`() {
        val result = BridgeParser.parse(snowflakeLine)
        assertTrue(result.errors.toString(), result.isValid)
        val line = result.lines.single()
        assertEquals("snowflake", line.transport)
        assertEquals("https://snowflake-broker.example/", line.params["url"])
        assertEquals("cdn.example.com,cdn2.example.com", line.params["fronts"])
        assertEquals("stun:stun.example.com:3478", line.params["ice"])
        assertEquals(setOf("snowflake"), result.transportsNeeded)
    }

    @Test
    fun `snowflake without fingerprint parses`() {
        val result = BridgeParser.parse(
            "snowflake 192.0.2.3:80 url=https://broker.example/ fronts=cdn.example.com",
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertNull(result.lines.single().fingerprint)
        assertEquals(2, result.lines.single().params.size)
    }

    @Test
    fun `webtunnel meek_lite and dnstt parse`() {
        val result = BridgeParser.parse(
            """
            webtunnel 192.0.2.20:443 $fingerprint url=https://example.com/secretpath
            meek_lite 192.0.2.21:443 $fingerprint2 url=https://meek.example/ front=cdn.example.com
            dnstt 192.0.2.22:53 $fingerprint
            """.trimIndent(),
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(
            setOf("webtunnel", "meek_lite", "dnstt"),
            result.transportsNeeded,
        )
    }

    @Test
    fun `legacy transports are parseable but not selectable`() {
        val result = BridgeParser.parse("scramblesuit 192.0.2.30:443 $fingerprint password=abc123")
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(setOf("scramblesuit"), result.transportsNeeded)
        assertTrue(BridgeTransport.ptNames.containsAll(
            setOf("obfs4", "snowflake", "webtunnel", "meek_lite", "dnstt",
                "obfs2", "obfs3", "scramblesuit"),
        ))
        // No selectable transport matches it except AUTO.
        assertTrue(BridgeParser.validateSelection(BridgeTransport.AUTO, result).isEmpty())
        assertFalse(BridgeParser.validateSelection(BridgeTransport.OBFS4, result).isEmpty())
    }

    @Test
    fun `Bridge prefix is stripped case-insensitively`() {
        val result = BridgeParser.parse(
            "Bridge $obfs4Line\nbridge 192.0.2.10:9001 $fingerprint2",
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(2, result.lines.size)
        assertEquals("Bridge $obfs4Line", result.lines[0].torrcLine())
        assertFalse(result.lines[0].torrcLine().contains("Bridge Bridge"))
    }

    @Test
    fun `transport name is case-insensitive and normalized`() {
        val result = BridgeParser.parse("OBFS4 192.0.2.1:443 $fingerprint cert=abc")
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals("obfs4", result.lines.single().transport)
    }

    @Test
    fun `comments and blank lines are skipped`() {
        val result = BridgeParser.parse(
            """
            # my bridges; pasted from bridges.torproject.org

            $obfs4Line
               # indented comment with "quotes" and ; semicolons

            192.0.2.10:9001 $fingerprint2
            """.trimIndent(),
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(2, result.lines.size)
    }

    @Test
    fun `empty input is valid with no lines`() {
        val result = BridgeParser.parse("  \n# only a comment\n")
        assertTrue(result.isValid)
        assertTrue(result.lines.isEmpty())
        assertTrue(result.transportsNeeded.isEmpty())
    }

    @Test
    fun `duplicate lines are deduped after normalization`() {
        val result = BridgeParser.parse(
            "$obfs4Line\nBridge $obfs4Line\n" +
                "obfs4 192.0.2.1:443 ${fingerprint.lowercase()} " +
                "cert=abcDEF0123+/xyzABC0123+/xyzABC0123+/xyzABC0123+/xyzABC0123+/xyzAB iat-mode=0",
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(1, result.lines.size)
    }

    @Test
    fun `ipv6 address parses and normalizes`() {
        val result = BridgeParser.parse("obfs4 [2001:DB8::1]:8443 $fingerprint cert=abc")
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals("[2001:db8::1]:8443", result.lines.single().address)
        assertEquals(
            "Bridge obfs4 [2001:db8::1]:8443 $fingerprint cert=abc",
            result.lines.single().torrcLine(),
        )
    }

    @Test
    fun `bare ipv6 and bracketed hostname are rejected`() {
        val bare = BridgeParser.parse("2001:db8::1:443 $fingerprint")
        assertFalse(bare.isValid)
        assertTrue(bare.lines.isEmpty())

        val bracketedHost = BridgeParser.parse("[bridge.example.com]:443 $fingerprint")
        assertFalse(bracketedHost.isValid)
        assertTrue(bracketedHost.lines.isEmpty())
    }

    @Test
    fun `bad ports are rejected`() {
        for (address in listOf(
            "192.0.2.1:0",
            "192.0.2.1:65536",
            "192.0.2.1:99999",
            "192.0.2.1:abc",
            "192.0.2.1:",
            "192.0.2.1",
            ":443",
        )) {
            val result = BridgeParser.parse("obfs4 $address $fingerprint cert=abc")
            assertFalse(address, result.isValid)
            assertTrue(address, result.lines.isEmpty())
            assertTrue(address, result.errors.single().startsWith("Line 1:"))
        }
    }

    @Test
    fun `missing address is rejected`() {
        for (input in listOf("obfs4", "Bridge", "Bridge obfs4", "snowflake")) {
            val result = BridgeParser.parse(input)
            assertFalse(input, result.isValid)
            assertTrue(input, result.lines.isEmpty())
        }
    }

    @Test
    fun `fingerprint must be 40 hex chars and is uppercased`() {
        val short = BridgeParser.parse("192.0.2.10:9001 ${fingerprint.dropLast(1)}")
        assertFalse(short.isValid)

        val nonHex = BridgeParser.parse("192.0.2.10:9001 ${"G".repeat(40)}")
        assertFalse(nonHex.isValid)

        val lower = BridgeParser.parse("192.0.2.10:9001 ${fingerprint.lowercase()}")
        assertTrue(lower.errors.toString(), lower.isValid)
        assertEquals(fingerprint, lower.lines.single().fingerprint)
    }

    @Test
    fun `injection attempts are rejected`() {
        val attempts = listOf(
            // Semicolon smuggling a second directive.
            "obfs4 192.0.2.1:443 $fingerprint cert=abc; SOCKSPort 0.0.0.0:9050",
            // Quotes around a value.
            "obfs4 192.0.2.1:443 $fingerprint cert=\"abc\"",
            "obfs4 192.0.2.1:443 $fingerprint cert='abc'",
            // Backtick.
            "obfs4 192.0.2.1:443 $fingerprint cert=`abc`",
            // Control character.
            "obfs4 192.0.2.1:443 $fingerprint cert=abc\u0007def",
            // Extra bare token after fingerprint.
            "obfs4 192.0.2.1:443 $fingerprint UseBridges",
            // Bare token after params.
            "obfs4 192.0.2.1:443 $fingerprint cert=abc extra",
        )
        for (attempt in attempts) {
            val result = BridgeParser.parse(attempt)
            assertFalse(attempt, result.isValid)
            assertTrue(attempt, result.lines.isEmpty())
        }
    }

    @Test
    fun `newline injection becomes a separate invalid line`() {
        val result = BridgeParser.parse("$obfs4Line\nSOCKSPort 0.0.0.0:9050")
        assertEquals(1, result.lines.size)
        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single().startsWith("Line 2:"))
        assertFalse(result.lines.single().torrcLine().contains("SOCKSPort"))
    }

    @Test
    fun `errors carry line number and reason but not line content`() {
        val result = BridgeParser.parse(
            "$obfs4Line\nobfs4 192.0.2.99:70000 $fingerprint cert=SECRETVALUE",
        )
        assertEquals(1, result.lines.size) // valid line still returned
        val error = result.errors.single()
        assertTrue(error.startsWith("Line 2:"))
        assertFalse(error.contains("SECRETVALUE"))
        assertFalse(error.contains("192.0.2.99"))
    }

    @Test
    fun `bad params are rejected`() {
        val emptyValue = BridgeParser.parse("obfs4 192.0.2.1:443 $fingerprint cert=")
        assertFalse(emptyValue.isValid)

        val badKey = BridgeParser.parse("obfs4 192.0.2.1:443 $fingerprint ce.rt=abc")
        assertFalse(badKey.isValid)
    }

    @Test
    fun `duplicate param keys keep the last value`() {
        val result = BridgeParser.parse(
            "obfs4 192.0.2.1:443 $fingerprint iat-mode=1 iat-mode=2",
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals("2", result.lines.single().params["iat-mode"])
    }

    @Test
    fun `transportsNeeded collects distinct transports`() {
        val result = BridgeParser.parse(
            "$obfs4Line\n$snowflakeLine\n192.0.2.10:9001 $fingerprint",
        )
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(setOf("obfs4", "snowflake"), result.transportsNeeded)
    }

    @Test
    fun `validateSelection auto always ok`() {
        val mixed = BridgeParser.parse("$obfs4Line\n192.0.2.10:9001 $fingerprint")
        assertTrue(BridgeParser.validateSelection(BridgeTransport.AUTO, mixed).isEmpty())
    }

    @Test
    fun `validateSelection plain requires all plain`() {
        val plain = BridgeParser.parse("192.0.2.10:9001 $fingerprint")
        assertTrue(BridgeParser.validateSelection(BridgeTransport.PLAIN, plain).isEmpty())

        val withObfs4 = BridgeParser.parse("192.0.2.10:9001 $fingerprint\n$obfs4Line")
        val errors = BridgeParser.validateSelection(BridgeTransport.PLAIN, withObfs4)
        assertEquals(1, errors.size)
        assertTrue(errors.single().contains("obfs4"))
    }

    @Test
    fun `validateSelection specific transport requires all lines to match`() {
        val obfs4Only = BridgeParser.parse(obfs4Line)
        assertTrue(BridgeParser.validateSelection(BridgeTransport.OBFS4, obfs4Only).isEmpty())

        val withPlain = BridgeParser.parse("$obfs4Line\n192.0.2.10:9001 $fingerprint")
        assertFalse(
            BridgeParser.validateSelection(BridgeTransport.OBFS4, withPlain).isEmpty(),
        )

        val snowflakeOnly = BridgeParser.parse(snowflakeLine)
        assertTrue(
            BridgeParser.validateSelection(BridgeTransport.SNOWFLAKE, snowflakeOnly).isEmpty(),
        )
        assertFalse(
            BridgeParser.validateSelection(BridgeTransport.OBFS4, snowflakeOnly).isEmpty(),
        )
    }

    @Test
    fun `validateSelection with no lines is ok`() {
        val empty = BridgeParser.parse("")
        for (selection in BridgeTransport.entries) {
            assertTrue(
                selection.id,
                BridgeParser.validateSelection(selection, empty).isEmpty(),
            )
        }
    }

    @Test
    fun `fromId resolves known ids and defaults to auto`() {
        assertEquals(BridgeTransport.AUTO, BridgeTransport.fromId(null))
        assertEquals(BridgeTransport.AUTO, BridgeTransport.fromId(""))
        assertEquals(BridgeTransport.AUTO, BridgeTransport.fromId("nonsense"))
        assertEquals(BridgeTransport.AUTO, BridgeTransport.fromId("auto"))
        assertEquals(BridgeTransport.PLAIN, BridgeTransport.fromId("plain"))
        assertEquals(BridgeTransport.OBFS4, BridgeTransport.fromId("obfs4"))
        assertEquals(BridgeTransport.SNOWFLAKE, BridgeTransport.fromId("snowflake"))
        assertEquals(BridgeTransport.WEBTUNNEL, BridgeTransport.fromId("webtunnel"))
        assertEquals(BridgeTransport.MEEK_LITE, BridgeTransport.fromId("meek_lite"))
        assertEquals(BridgeTransport.DNSTT, BridgeTransport.fromId("dnstt"))
    }
}
