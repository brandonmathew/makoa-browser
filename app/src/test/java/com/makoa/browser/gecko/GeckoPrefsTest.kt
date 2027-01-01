package com.makoa.browser.gecko

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoPrefsTest {

    @Test
    fun `proxy points at loopback tor socks with remote dns`() {
        val prefs = GeckoPrefs.prefs(socksPort = 9150)
        assertEquals(1, prefs["network.proxy.type"])
        assertEquals("127.0.0.1", prefs["network.proxy.socks"])
        assertEquals(9150, prefs["network.proxy.socks_port"])
        assertEquals(5, prefs["network.proxy.socks_version"])
        assertEquals(true, prefs["network.proxy.socks_remote_dns"])
        assertEquals("", prefs["network.proxy.no_proxies_on"])
    }

    @Test
    fun `dns over https and webrtc are off`() {
        val prefs = GeckoPrefs.prefs()
        assertEquals(5, prefs["network.trr.mode"])
        assertEquals(false, prefs["media.peerconnection.enabled"])
    }

    @Test
    fun `fingerprinting resistance and letterboxing on`() {
        val prefs = GeckoPrefs.prefs()
        assertEquals(true, prefs["privacy.resistFingerprinting"])
        assertEquals(true, prefs["privacy.resistFingerprinting.letterboxing"])
    }

    @Test
    fun `yaml renders quoted strings and raw numbers`() {
        val yaml = GeckoPrefs.renderConfigYaml()
        assertTrue(yaml.startsWith("prefs:\n"))
        assertTrue(yaml.contains("network.proxy.socks: \"127.0.0.1\""))
        assertTrue(yaml.contains("network.proxy.socks_port: 9150"))
        assertTrue(yaml.contains("media.peerconnection.enabled: false"))
    }

    @Test
    fun `critical prefs are all present in the map`() {
        val prefs = GeckoPrefs.prefs()
        GeckoPrefs.criticalProxyPrefs.forEach { key ->
            assertTrue("missing $key", prefs.containsKey(key))
        }
    }
}
