package com.makoa.browser.userscripts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserscriptLogicTest {

    private val fixture = """
        // ==UserScript==
        // @name         Example Enhancer
        // @namespace    example.local
        // @version      1.2.3
        // @description  Generic fixture script
        // @match        https://*.example.com/video/*
        // @match        http://exampleonionaddressexampleonionaddressexampleonionaddr.onion/page/*
        // @exclude      https://*.example.com/video/private/*
        // @run-at       document-end
        // @grant        GM_setValue
        // @grant        GM_getValue
        // @grant        GM_xmlhttpRequest
        // @grant        GM_download
        // @grant        Makoa_newIdentity
        // @require      https://cdn.example.com/lib.js
        // @resource     style https://cdn.example.com/style.css
        // @connect      api.example.com
        // @connect      *.onion
        // @updateURL    https://example.com/enhancer.meta.js
        // @downloadURL  https://example.com/enhancer.user.js
        // ==/UserScript==

        (function () { 'use strict'; GM_log('fixture'); })();
    """.trimIndent()

    @Test
    fun metadataParsesAllFields() {
        val result = UserscriptMetadataParser.parse(fixture)
        assertTrue(result.errors.toString(), result.isValid)
        val meta = result.metadata!!
        assertEquals("Example Enhancer", meta.name)
        assertEquals("example.local", meta.namespace)
        assertEquals("1.2.3", meta.version)
        assertEquals(2, meta.matches.size)
        assertEquals(RunAt.DOCUMENT_END, meta.runAt)
        assertTrue(meta.hasGrant("GM_xmlhttpRequest"))
        assertEquals(
            listOf("https://cdn.example.com/lib.js"), meta.requires,
        )
        assertEquals(1, meta.resources.size)
        assertEquals("style", meta.resources[0].name)
        assertEquals(
            setOf(
                ScriptPermission.SAVE_TO_FOLDER,
                ScriptPermission.NEW_IDENTITY,
            ),
            meta.requestedPermissions,
        )
        assertEquals(
            "example.local::Example Enhancer", meta.identityKey,
        )
    }

    @Test
    fun metadataErrorsCarryLineNumbers() {
        val bad = """
            // ==UserScript==
            // @version 1.0
            // @match notaurl
            // @run-at whenever
            // ==/UserScript==
        """.trimIndent()
        val result = UserscriptMetadataParser.parse(bad)
        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.message.contains("@name") })
        assertTrue(
            result.errors.any {
                it.line == 3 && it.message.contains("@match")
            },
        )
        assertTrue(
            result.errors.any {
                it.line == 4 && it.message.contains("@run-at")
            },
        )
    }

    @Test
    fun missingBlockAndGrantNoneCombinationAreErrors() {
        assertFalse(
            UserscriptMetadataParser.parse("console.log(1)")
                .isValid,
        )
        val nonePlus = """
            // ==UserScript==
            // @name X
            // @match https://example.com/*
            // @grant none
            // @grant GM_log
            // ==/UserScript==
        """.trimIndent()
        assertFalse(UserscriptMetadataParser.parse(nonePlus).isValid)
    }

    @Test
    fun matchPatternsSchemeHostPathAndOnion() {
        val meta = UserscriptMetadataParser.parse(fixture).metadata!!
        assertTrue(
            ScriptMatcher.matches(
                meta, "https://www.example.com/video/382985",
            ),
        )
        assertTrue(
            ScriptMatcher.matches(
                meta, "https://example.com/video/1?x=2",
            ),
        )
        assertFalse(
            ScriptMatcher.matches(
                meta, "http://www.example.com/video/1",
            ),
        )
        assertFalse(
            ScriptMatcher.matches(
                meta, "https://www.example.com/other/1",
            ),
        )
        assertFalse(
            ScriptMatcher.matches(
                meta, "https://www.example.com/video/private/1",
            ),
        )
        assertTrue(
            ScriptMatcher.matches(
                meta,
                "http://exampleonionaddressexampleonionaddress" +
                    "exampleonionaddr.onion/page/2",
            ),
        )
        // Never inject into browser/extension pages.
        assertFalse(ScriptMatcher.matches(meta, "about:blank"))
        assertFalse(
            ScriptMatcher.matches(
                meta, "moz-extension://abc/page.html",
            ),
        )
        assertFalse(
            ScriptMatcher.matches(meta, "data:text/html,hi"),
        )
    }

    @Test
    fun matchPatternParsingAndRegex() {
        assertTrue(MatchPattern.parse("*://*.example.com/*").isSuccess)
        assertTrue(MatchPattern.parse("<all_urls>").isSuccess)
        assertTrue(MatchPattern.parse("https://example.com").isFailure)
        assertTrue(
            MatchPattern.parse("ftp://example.com/*").isFailure,
        )
        assertTrue(
            MatchPattern.parse("https://exam*ple.com/*").isFailure,
        )
        val pattern = MatchPattern.parse(
            "https://*.example.com/video/*",
        ).getOrThrow()
        val regex = Regex(pattern.toRegexString())
        assertTrue(regex.matches("https://a.example.com/video/1"))
        assertTrue(regex.matches("https://example.com/video/1"))
        assertFalse(regex.matches("https://evil-example.com/video/1"))
        assertFalse(regex.matches("http://a.example.com/video/1"))
    }

    @Test
    fun includeExcludeGlobsAndRegex() {
        val meta = UserscriptMetadata(
            name = "X",
            includes = listOf("*://example.com/*", "/\\/item\\/\\d+/"),
            excludes = listOf("https://example.com/item/private*"),
        )
        assertTrue(
            ScriptMatcher.matches(meta, "https://example.com/item/42"),
        )
        assertTrue(
            ScriptMatcher.matches(
                meta, "https://other.example/item/42",
            ),
        )
        assertFalse(
            ScriptMatcher.matches(
                meta, "https://example.com/item/private1",
            ),
        )
        // The *://example.com/* include glob covers /about too.
        assertTrue(
            ScriptMatcher.matches(meta, "https://example.com/about"),
        )
        assertFalse(
            ScriptMatcher.matches(meta, "https://other.example/about"),
        )
    }

    @Test
    fun connectRules() {
        val connects = listOf("api.example.com", "*.onion", "self")
        assertTrue(
            ConnectRules.connectAllows(
                connects,
                "https://example.com/page",
                "https://api.example.com/data",
            ),
        )
        assertTrue(
            ConnectRules.connectAllows(
                connects,
                "https://example.com/page",
                "http://abc.onion/data",
            ),
        )
        assertTrue(
            ConnectRules.connectAllows(
                connects,
                "https://example.com/page",
                "https://example.com/other",
            ),
        )
        assertFalse(
            ConnectRules.connectAllows(
                connects,
                "https://example.com/page",
                "https://evil.example.net/data",
            ),
        )
        assertTrue(
            ConnectRules.isSameOrigin(
                "https://example.com/a", "https://example.com/b",
            ),
        )
        assertFalse(
            ConnectRules.isSameOrigin(
                "https://example.com/a", "http://example.com/b",
            ),
        )
        assertFalse(
            ConnectRules.isSameOrigin(
                "https://example.com/a",
                "https://sub.example.com/b",
            ),
        )
    }

    @Test
    fun authenticatorRejectsContentChannelAndSpoofing() {
        val meta = UserscriptMetadataParser.parse(fixture).metadata!!
        // Page/content-script channel can never call GM APIs.
        val content = GmCallAuthenticator.authorize(
            channel =
                GmCallAuthenticator.Channel.CONTENT_NATIVE_MESSAGE,
            scriptEnabled = true,
            metadata = meta,
            method = "setValue",
            approvedPermissions = emptySet(),
        )
        assertFalse(content.allowed)
        // Background channel with the grant is allowed.
        val background = GmCallAuthenticator.authorize(
            channel = GmCallAuthenticator.Channel.BACKGROUND_PORT,
            scriptEnabled = true,
            metadata = meta,
            method = "setValue",
            approvedPermissions = emptySet(),
        )
        assertTrue(background.allowed)
        // Disabled script, missing grant, grant-none all denied.
        assertFalse(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = false,
                metadata = meta,
                method = "setValue",
                approvedPermissions = emptySet(),
            ).allowed,
        )
        assertFalse(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta.copy(grants = listOf("GM_log")),
                method = "setValue",
                approvedPermissions = emptySet(),
            ).allowed,
        )
        assertFalse(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta.copy(grants = listOf("none")),
                method = "log",
                approvedPermissions = emptySet(),
            ).allowed,
        )
        assertFalse(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta,
                method = "notARealMethod",
                approvedPermissions = emptySet(),
            ).allowed,
        )
    }

    @Test
    fun authenticatorPermissionAndConnectGates() {
        val meta = UserscriptMetadataParser.parse(fixture).metadata!!
        val download = GmCallAuthenticator.authorize(
            GmCallAuthenticator.Channel.BACKGROUND_PORT,
            scriptEnabled = true,
            metadata = meta,
            method = "download",
            approvedPermissions = emptySet(),
            targetUrl = "https://example.com/file.mp4",
        )
        assertFalse(download.allowed)
        assertEquals("permission:save-to-folder", download.reason)
        assertTrue(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta,
                method = "download",
                approvedPermissions =
                    setOf(ScriptPermission.SAVE_TO_FOLDER),
                targetUrl = "https://example.com/file.mp4",
            ).allowed,
        )
        // Cross-origin XHR to an unlisted host needs approval.
        val xhr = GmCallAuthenticator.authorize(
            GmCallAuthenticator.Channel.BACKGROUND_PORT,
            scriptEnabled = true,
            metadata = meta,
            method = "xmlhttpRequest",
            approvedPermissions = emptySet(),
            pageUrl = "https://example.com/page",
            targetUrl = "https://unknown.example.net/data",
        )
        assertFalse(xhr.allowed)
        assertEquals("connect:unknown.example.net", xhr.reason)
        // @connect-listed and same-origin pass without a prompt.
        assertTrue(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta,
                method = "xmlhttpRequest",
                approvedPermissions = emptySet(),
                pageUrl = "https://example.com/page",
                targetUrl = "https://api.example.com/data",
            ).allowed,
        )
        assertTrue(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta,
                method = "xmlhttpRequest",
                approvedPermissions = emptySet(),
                pageUrl = "https://example.com/page",
                targetUrl = "https://example.com/data",
            ).allowed,
        )
        // Approved connect host passes.
        assertTrue(
            GmCallAuthenticator.authorize(
                GmCallAuthenticator.Channel.BACKGROUND_PORT,
                scriptEnabled = true,
                metadata = meta,
                method = "xmlhttpRequest",
                approvedPermissions = emptySet(),
                pageUrl = "https://example.com/page",
                targetUrl = "https://unknown.example.net/data",
                approvedConnectHosts = setOf("unknown.example.net"),
            ).allowed,
        )
    }

    @Test
    fun storageIsolationModel() {
        // Storage records are keyed (scriptId, key): the same key
        // under two scripts is two rows. Model-level assertion of
        // the isolation the DAO enforces.
        val a = ScriptStorageRecord(1, "token", "\"a\"", 0)
        val b = ScriptStorageRecord(2, "token", "\"b\"", 0)
        assertEquals(1L, a.scriptId)
        assertEquals(2L, b.scriptId)
        assertTrue(a != b)
        // Permission records likewise cannot leak across scripts.
        val permA = ScriptPermissionRecord(
            1, ScriptPermission.NEW_IDENTITY.id, 0,
        )
        assertEquals(1L, permA.scriptId)
    }

    @Test
    fun requireHashPinningAndInstallReview() {
        val body = "window.lib = {};"
        val require = CachedRequire(
            url = "https://cdn.example.com/lib.js",
            sha256 = ScriptHash.sha256Hex(body),
            sizeBytes = body.toByteArray().size,
            body = body,
        )
        assertEquals(
            require.sha256, ScriptHash.sha256Hex(body),
        )
        assertTrue(
            ScriptHash.sha256Hex(body) !=
                ScriptHash.sha256Hex(body + " "),
        )
        val meta = UserscriptMetadataParser.parse(fixture).metadata!!
        val review = InstallReviewBuilder.build(
            source = fixture,
            metadata = meta,
            requires = listOf(require),
            origin = "https://example.com/enhancer.user.js",
            existingId = 7,
            existingVersion = "1.0.0",
            existingGrants = listOf("GM_log"),
            existingHash = "0".repeat(64),
        )
        assertTrue(review.isUpdate)
        assertTrue(review.hashChanged)
        assertTrue(review.addedGrants.contains("GM_download"))
        assertEquals(ScriptHash.sha256Hex(fixture), review.sourceSha256)
        assertNotNull(review.nativePermissions)
    }

    @Test
    fun versionCompare() {
        assertTrue(VersionCompare.isNewer("1.2.4", "1.2.3"))
        assertTrue(VersionCompare.isNewer("2.0", "1.9.9"))
        assertFalse(VersionCompare.isNewer("1.2.3", "1.2.3"))
        assertFalse(VersionCompare.isNewer("1.2", "1.2.1"))
        assertEquals(0, VersionCompare.compare("1.0", "1.0.0"))
    }

    @Test
    fun editorValidationRejectsOversizeAndBadRequire() {
        val badRequire = """
            // ==UserScript==
            // @name X
            // @match https://example.com/*
            // @require ftp://example.com/lib.js
            // ==/UserScript==
        """.trimIndent()
        val result = UserscriptMetadataParser.parse(badRequire)
        assertFalse(result.isValid)
        assertTrue(
            result.errors.any { it.message.contains("@require") },
        )
        val oversize = "// ==UserScript==\n// @name X\n" +
            "// @match https://example.com/*\n" +
            "// ==/UserScript==\n" + "x".repeat(2_200_000)
        assertFalse(UserscriptMetadataParser.parse(oversize).isValid)
    }

    @Test
    fun overrideRegexesCoverMatchesAndIncludes() {
        val meta = UserscriptMetadata(
            name = "X",
            matches = listOf("https://*.example.com/video/*"),
            includes = listOf("*://example.org/*"),
        )
        val regexes = ScriptMatcher.overrideRegexes(meta)
            .map { Regex(it) }
        assertTrue(
            regexes.any {
                it.matches("https://a.example.com/video/1")
            },
        )
        assertTrue(
            regexes.any { it.matches("https://example.org/page") },
        )
        assertFalse(
            regexes.any { it.matches("https://unrelated.example/") },
        )
    }
}
