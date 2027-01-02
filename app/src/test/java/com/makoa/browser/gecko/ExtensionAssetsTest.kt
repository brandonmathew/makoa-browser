package com.makoa.browser.gecko

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.2 device-proven root cause: content-script native
 * messages are dispatched to the session-level delegate
 * (session.webExtensionController.setMessageDelegate), which
 * the app never registered — content-ready/page-snapshot were
 * lost while background native messaging worked. These tests
 * pin the manifest/background contract that fix relies on.
 */
class ExtensionAssetsTest {

    private fun asset(name: String): String {
        val candidates = listOf(
            File("src/main/assets/extensions/makoa-bridge/$name"),
            File("app/src/main/assets/extensions/makoa-bridge/$name"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun manifestDeclaresSpanningAndContentMessaging() {
        val manifest = asset("manifest.json")
        assertTrue(manifest.contains("\"incognito\": \"spanning\""))
        assertTrue(manifest.contains("\"version\": \"0.5.3\""))
        assertTrue(manifest.contains("\"nativeMessagingFromContent\""))
        assertTrue(manifest.contains("\"geckoViewAddons\""))
        assertTrue(manifest.contains("\"nativeMessaging\""))
    }

    @Test
    fun backgroundCollectIsBoundedAndAlwaysReplies() {
        val background = asset("background.js")
        // executeScript collector is the primary path.
        assertTrue(background.contains("makoaCollectPage"))
        assertTrue(background.contains("collectPath: \"executeScript\""))
        // Every native-command await is timeout-bounded.
        assertTrue(background.contains("withTimeout("))
        assertTrue(background.contains("executeScript-collect"))
        // Errors always become page-snapshot-error, never silence.
        assertTrue(background.contains("page-snapshot-error"))
        // requestId passes through as the exact string native sent.
        assertTrue(background.contains("requestId: message.requestId"))
        // Native port reconnects after disconnect.
        assertTrue(background.contains("connectNativePort"))
        assertTrue(background.contains("onDisconnect"))
    }

    @Test
    fun contentScriptStillReportsReady() {
        val content = asset("content.js")
        assertTrue(content.contains("\"content-ready\""))
        assertTrue(content.contains("\"page-snapshot\""))
    }
}
