package com.pengtou.badgelite.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateProtocolTest {
    @Test
    fun normalizesVersionStrings() {
        assertEquals("0.1.0", UpdateProtocol.normalizeVersion("v0.1.0"))
        assertEquals("0.1.0", UpdateProtocol.normalizeVersion(" V0.1.0 "))
        assertEquals("1.2.3.4", UpdateProtocol.normalizeVersion("1.2.3.4"))
        assertNull(UpdateProtocol.normalizeVersion(""))
        assertNull(UpdateProtocol.normalizeVersion("v"))
        assertNull(UpdateProtocol.normalizeVersion("v0.1.0-beta"))
        assertNull(UpdateProtocol.normalizeVersion("v0.1.0.1.2"))
        assertNull(UpdateProtocol.normalizeVersion("v0..1"))
        assertNull(UpdateProtocol.normalizeVersion("v1234567.0"))
    }

    @Test
    fun comparesVersionsNumerically() {
        assertTrue(UpdateProtocol.isNewerVersion("v0.1.1", "0.1.0"))
        assertTrue(UpdateProtocol.isNewerVersion("0.1.10", "0.1.9"))
        assertTrue(UpdateProtocol.isNewerVersion("0.2.0", "0.1.99"))
        assertTrue(UpdateProtocol.isNewerVersion("1.0.0", "0.9.9"))
        assertTrue(UpdateProtocol.isNewerVersion("0.1.1", "0.1"))
        assertFalse(UpdateProtocol.isNewerVersion("0.1.0", "v0.1.0"))
        assertFalse(UpdateProtocol.isNewerVersion("0.1", "0.1.0"))
        assertFalse(UpdateProtocol.isNewerVersion("0.0.9", "0.1.0"))
        assertFalse(UpdateProtocol.isNewerVersion("invalid", "0.1.0"))
        assertFalse(UpdateProtocol.isNewerVersion("0.1.1", "invalid"))
    }

    @Test
    fun parsesReleaseAndPicksApkAsset() {
        val json = """
            {
              "tag_name": "v0.1.1",
              "body": "  修复若干问题  ",
              "html_url": "https://github.com/Alzeros/BadgeForAndroid/releases/tag/v0.1.1",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "BadgeForAndroid-v0.1.1.apk.sha256",
                  "browser_download_url": "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.1.1/BadgeForAndroid-v0.1.1.apk.sha256"
                },
                {
                  "name": "other.apk",
                  "browser_download_url": "https://example.com/other.apk"
                },
                {
                  "name": "BadgeForAndroid-v0.1.1.apk",
                  "browser_download_url": "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.1.1/BadgeForAndroid-v0.1.1.apk"
                }
              ]
            }
        """.trimIndent()
        val release = UpdateProtocol.parseLatestRelease(json)
        assertNotNull(release)
        release!!
        assertEquals("0.1.1", release.version)
        assertEquals("v0.1.1", release.tagName)
        assertEquals("修复若干问题", release.notes)
        assertEquals("BadgeForAndroid-v0.1.1.apk", release.apkName)
        assertEquals(
            "https://github.com/Alzeros/BadgeForAndroid/releases/download/v0.1.1/BadgeForAndroid-v0.1.1.apk",
            release.apkUrl
        )
        assertEquals(
            "https://github.com/Alzeros/BadgeForAndroid/releases/tag/v0.1.1",
            release.pageUrl
        )
    }

    @Test
    fun fallsBackToFirstHttpsApkAsset() {
        val json = """
            {
              "tag_name": "0.2.0",
              "assets": [
                {"name": "app.apk", "browser_download_url": "http://insecure.example.com/app.apk"},
                {"name": "app.apk", "browser_download_url": "https://example.com/app.apk"},
                {"name": "notes.txt", "browser_download_url": "https://example.com/notes.txt"}
              ]
            }
        """.trimIndent()
        val release = UpdateProtocol.parseLatestRelease(json)
        assertNotNull(release)
        assertEquals("0.2.0", release!!.version)
        assertEquals("https://example.com/app.apk", release.apkUrl)
        assertEquals("app.apk", release.apkName)
        assertEquals("", release.notes)
        assertEquals("", release.pageUrl)
    }

    @Test
    fun rejectsDraftPrereleaseOrMalformedRelease() {
        assertNull(UpdateProtocol.parseLatestRelease("{not json"))
        assertNull(UpdateProtocol.parseLatestRelease("""{"tag_name":"v0.1.1","draft":true}"""))
        assertNull(UpdateProtocol.parseLatestRelease("""{"tag_name":"v0.1.1","prerelease":true}"""))
        assertNull(UpdateProtocol.parseLatestRelease("""{"tag_name":"bad-tag"}"""))
        assertNull(UpdateProtocol.parseLatestRelease("""{"assets":[]}"""))

        val noAssets = UpdateProtocol.parseLatestRelease("""{"tag_name":"v0.1.1","draft":false,"prerelease":false}""")
        assertNotNull(noAssets)
        assertNull(noAssets!!.apkUrl)
        assertNull(noAssets.apkName)
    }
}
