package com.makoa.browser.tor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorConfigTest {

    @Test
    fun `socks is loopback only with policy`() {
        val torrc = TorConfig.buildTorrc()
        assertTrue(torrc.contains("SOCKSPort 127.0.0.1:9150"))
        assertTrue(torrc.contains("SocksPolicy accept 127.0.0.1"))
        assertTrue(torrc.contains("SocksPolicy reject *"))
        assertTrue(torrc.contains("ClientOnly 1"))
    }

    @Test
    fun `no http tunnel or dns listeners`() {
        val torrc = TorConfig.buildTorrc()
        assertTrue(torrc.contains("HTTPTunnelPort 0"))
        assertTrue(torrc.contains("DNSPort 0"))
    }

    @Test
    fun `bridges off by default`() {
        val torrc = TorConfig.buildTorrc()
        assertFalse(torrc.contains("UseBridges"))
        assertFalse(torrc.contains("Bridge "))
    }

    @Test
    fun `bridge lines are rendered and normalized`() {
        val torrc = TorConfig.buildTorrc(
            TorConfig.BridgeSettings(
                enabled = true,
                bridgeLines = listOf("Bridge obfs4 192.0.2.1:443 FINGERPRINT"),
                transportPluginLines = listOf(
                    "obfs4 socks5 127.0.0.1:47351",
                ),
            ),
        )
        assertTrue(torrc.contains("UseBridges 1"))
        assertTrue(torrc.contains("Bridge obfs4 192.0.2.1:443 FINGERPRINT"))
        assertFalse(torrc.contains("Bridge Bridge"))
    }
}
