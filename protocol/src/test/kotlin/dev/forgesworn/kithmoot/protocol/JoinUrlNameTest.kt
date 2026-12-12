package dev.forgesworn.kithmoot.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JoinUrlNameTest {
    private val base = "https://example.test/j/"
    private val secret = ByteArray(32) { 3 }
    private val relays = listOf("wss://relay.example/")

    @Test
    fun `reads the name in a web room link`() {
        // The web client supplies an ice hint list as well as the name.
        val payload = """{"s":"${base64UrlEncode(secret)}","r":["wss://relay.example/"],"i":[],"n":"Sunday walks"}"""
        val link = "$base#${base64UrlEncode(payload.toByteArray(Charsets.UTF_8))}"

        assertEquals(JoinPayload(secret, relays, null, "Sunday walks"), decodeJoinUrl(link))
    }

    @Test
    fun `cleans the name when encoding and decoding`() {
        val expected = JoinPayload(secret, relays, null, "Sunday walks")
        val clean = encodeJoinUrl(base, secret, relays, name = "Sunday walks")
        val dirty = encodeJoinUrl(base, secret, relays, name = " Sunday\n \u202Ewalks ")
        val payload = """{"s":"${base64UrlEncode(secret)}","r":["wss://relay.example/"],"n":" Sunday\n\u202Ewalks "}"""
        val incoming = "$base#${base64UrlEncode(payload.toByteArray(Charsets.UTF_8))}"

        assertEquals(clean, dirty)
        assertEquals(expected, decodeJoinUrl(incoming))
        assertEquals(expected, decodeJoinUrl(dirty))
    }

    @Test
    fun `treats a missing or non-text name as unnamed`() {
        val unnamed = encodeJoinUrl(base, secret, relays)
        val payload = """{"s":"${base64UrlEncode(secret)}","r":["wss://relay.example/"],"n":42}"""
        val nonText = "$base#${base64UrlEncode(payload.toByteArray(Charsets.UTF_8))}"

        assertEquals(unnamed, encodeJoinUrl(base, secret, relays, name = " \u202E "))
        assertNull(decodeJoinUrl(unnamed).name)
        assertNull(decodeJoinUrl(nonText).name)
    }
}
