package com.makoa.browser.gecko

import com.makoa.browser.settings.SecurityLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoPrefsPhase1Test {

    @Test
    fun `isolation and total cookie protection on`() {
        val prefs = GeckoPrefs.prefs()
        assertEquals(true, prefs["privacy.firstparty.isolate"])
        assertEquals(5, prefs["network.cookie.cookieBehavior"])
        assertEquals(5, prefs["network.cookie.cookieBehavior.pbmode"])
    }

    @Test
    fun `sensors notifications and permissions denied by default`() {
        val prefs = GeckoPrefs.prefs()
        assertEquals(false, prefs["media.navigator.enabled"])
        assertEquals(false, prefs["device.sensors.enabled"])
        assertEquals(false, prefs["dom.webnotifications.enabled"])
        assertEquals(2, prefs["permissions.default.geo"])
        assertEquals(2, prefs["permissions.default.camera"])
        assertEquals(2, prefs["permissions.default.microphone"])
    }

    @Test
    fun `telemetry and captive portal off, ua standardized`() {
        val prefs = GeckoPrefs.prefs()
        assertEquals(false, prefs["toolkit.telemetry.enabled"])
        assertEquals(false, prefs["network.captive-portal-service.enabled"])
        assertTrue(
            (prefs["general.useragent.override"] as String)
                .contains("Android 10"),
        )
    }

    @Test
    fun `security level changes autoplay fonts mathml svg webgl`() {
        val standard = GeckoPrefs.prefs(level = SecurityLevel.STANDARD)
        assertEquals(1, standard["media.autoplay.default"])
        assertEquals(true, standard["gfx.downloadable_fonts.enabled"])
        assertEquals(false, standard["webgl.disabled"])

        val safer = GeckoPrefs.prefs(level = SecurityLevel.SAFER)
        assertEquals(5, safer["media.autoplay.default"])
        assertEquals(false, safer["gfx.downloadable_fonts.enabled"])
        assertEquals(true, safer["mathml.disabled"])
        assertEquals(true, safer["webgl.disabled"])
        assertEquals(false, safer["svg.disabled"])

        val safest = GeckoPrefs.prefs(level = SecurityLevel.SAFEST)
        assertEquals(true, safest["svg.disabled"])
    }

    @Test
    fun `level prefs present in every level map`() {
        SecurityLevel.entries.forEach { level ->
            val prefs = GeckoPrefs.prefs(level = level)
            GeckoPrefs.securityLevelPrefs.forEach { key ->
                assertTrue("$level missing $key", prefs.containsKey(key))
            }
            GeckoPrefs.criticalProxyPrefs.forEach { key ->
                assertTrue("$level missing $key", prefs.containsKey(key))
            }
        }
    }
}
