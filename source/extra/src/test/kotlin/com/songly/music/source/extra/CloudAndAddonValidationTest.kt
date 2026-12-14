package com.songly.music.source.extra

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudAndAddonValidationTest {

    @Test
    fun `accepts https URLs and local LAN HTTP endpoints cleanly`() {
        assertEquals("https://music.example.com", validateServerUrl("https://music.example.com/ "))
        assertEquals("http://localhost:4533", validateServerUrl("http://localhost:4533/"))
        assertEquals("http://nas.local:4533", validateServerUrl("http://nas.local:4533"))
    }

    @Test(expected = IllegalStateException::class)
    fun `rejects public cleartext http server URLs`() {
        validateServerUrl("http://public-navidrome.example.com:4533")
    }
}
