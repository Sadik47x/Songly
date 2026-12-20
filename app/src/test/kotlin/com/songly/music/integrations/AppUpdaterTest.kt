package com.songly.music.integrations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun `custom update json distinguishes soft vs mandatory force update`() {
        val softJson = """
            {
              "latestVersionCode": 3,
              "latestVersionName": "1.1.0",
              "minVersionCode": 2,
              "apkUrl": "https://example.com/songly-1.1.0.apk",
              "notes": "Smooth new transitions"
            }
        """.trimIndent()
        val soft = UpdateManifestParser.parse(softJson, currentVersionCode = 2)
        assertNotNull(soft)
        assertFalse(soft!!.isMandatory)
        assertEquals("1.1.0", soft.latestVersionName)

        val forceJson = """
            {
              "latestVersionCode": 4,
              "latestVersionName": "1.2.0",
              "minVersionCode": 2,
              "force": true,
              "apkUrl": "https://example.com/songly-1.2.0.apk",
              "notes": "Security and playback update"
            }
        """.trimIndent()
        val mandatory = UpdateManifestParser.parse(forceJson, currentVersionCode = 2)
        assertNotNull(mandatory)
        assertTrue(mandatory!!.isMandatory)

        // Up-to-date build ignores update
        assertNull(UpdateManifestParser.parse(forceJson, currentVersionCode = 4))
    }

    @Test
    fun `github releases latest payload parses tag version and apk asset`() {
        val ghJson = """
            {
              "tag_name": "v1.1.0",
              "name": "Songly v1.1.0 [vc:3]",
              "html_url": "https://github.com/sadik/Songly/releases/tag/v1.1.0",
              "body": "Bug fixes\n[FORCE_UPDATE]",
              "assets": [
                {
                  "name": "Songly-v1.1.0.apk",
                  "browser_download_url": "https://github.com/sadik/Songly/releases/download/v1.1.0/Songly-v1.1.0.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = UpdateManifestParser.parse(ghJson, currentVersionCode = 2)
        assertNotNull(parsed)
        assertEquals(3, parsed?.latestVersionCode)
        assertTrue(parsed!!.isMandatory)
        assertEquals(
            "https://github.com/sadik/Songly/releases/download/v1.1.0/Songly-v1.1.0.apk",
            parsed.apkUrl
        )
    }

    @Test
    fun `minVersionCode above installed forces mandatory update even without force boolean`() {
        val minJson = """
            {
              "latestVersionCode": 6,
              "latestVersionName": "1.0.4",
              "minVersionCode": 6,
              "apkUrl": "https://github.com/Sadik47x/Songly/releases/download/v1.0.4/Songly-v1.0.4.apk",
              "notes": "Low-ping Cloudflare party sync + Vibe DSP"
            }
        """.trimIndent()
        val parsed = UpdateManifestParser.parse(minJson, currentVersionCode = 5)
        assertNotNull(parsed)
        assertTrue(parsed!!.isMandatory)
        assertEquals(6, parsed.latestVersionCode)
        assertNull(UpdateManifestParser.parse(minJson, currentVersionCode = 6))
    }
}
