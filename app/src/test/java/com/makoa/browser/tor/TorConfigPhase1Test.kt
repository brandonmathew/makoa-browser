package com.makoa.browser.tor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorConfigPhase1Test {

    @Test
    fun `fromParsed renders plugin lines with allocated ports`() {
        val parsed = BridgeParser.parse(
            "obfs4 192.0.2.1:443 " +
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA cert=abc iat-mode=0",
        )
        assertTrue(parsed.isValid)
        val settings = TorConfig.BridgeSettings.fromParsed(
            enabled = true,
            parsed = parsed,
            transportPorts = mapOf("obfs4" to 47351),
        )
        val torrc = TorConfig.buildTorrc(settings)
        assertTrue(torrc.contains("UseBridges 1"))
        assertTrue(
            torrc.contains(
                "ClientTransportPlugin obfs4 socks5 127.0.0.1:47351",
            ),
        )
        assertTrue(torrc.contains("Bridge obfs4 192.0.2.1:443"))
    }

    @Test
    fun `plain bridges need no transport plugin`() {
        val parsed = BridgeParser.parse(
            "192.0.2.2:9001 BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB",
        )
        val settings = TorConfig.BridgeSettings.fromParsed(
            enabled = true,
            parsed = parsed,
            transportPorts = emptyMap(),
        )
        val torrc = TorConfig.buildTorrc(settings)
        assertTrue(torrc.contains("Bridge 192.0.2.2:9001"))
        assertFalse(torrc.contains("ClientTransportPlugin"))
    }

    @Test
    fun `disabled bridges render no bridge lines`() {
        val parsed = BridgeParser.parse("obfs4 192.0.2.1:443 cert=abc")
        val settings = TorConfig.BridgeSettings.fromParsed(
            enabled = false,
            parsed = parsed,
            transportPorts = mapOf("obfs4" to 47351),
        )
        val torrc = TorConfig.buildTorrc(settings)
        assertFalse(torrc.contains("UseBridges"))
    }
}
