package dev.forgesworn.kithmoot.session

import android.content.SharedPreferences
import kotlin.test.*

class MediaStorageChoiceTest {
    @Test fun `ForgeSworn hosts are recognised whatever the case, path or trailing dot`() {
        assertTrue(isForgeSwornHost("https://kithmoot.forgesworn.dev"))
        assertTrue(isForgeSwornHost("https://KITHMOOT.forgesworn.dev/"))
        assertTrue(isForgeSwornHost("https://shelter.forgesworn.dev"))
        assertTrue(isForgeSwornHost("https://forgesworn.dev"))
        assertTrue(isForgeSwornHost("https://kithmoot.app"))
        assertTrue(isForgeSwornHost("https://files.kithmoot.app"))
        assertTrue(isForgeSwornHost("https://kithmoot.forgesworn.dev."))
        assertTrue(isForgeSwornHost("https://FORGESWORN.DEV.:8443/"))
        assertTrue(isForgeSwornHost("  https://kithmoot.forgesworn.dev  "))
    }

    @Test fun `only the host decides, so a ForgeSworn name elsewhere in the address is not one`() {
        assertFalse(isForgeSwornHost("https://notforgesworn.dev"))
        assertFalse(isForgeSwornHost("https://forgesworn.dev.example.com"))
        assertFalse(isForgeSwornHost("https://kithmoot.app.example.com"))
        assertFalse(isForgeSwornHost("https://evil.example/kithmoot.forgesworn.dev"))
        assertFalse(isForgeSwornHost("https://kithmoot.forgesworn.dev@evil.example"))
        assertTrue(isForgeSwornHost("https://evil.example@kithmoot.forgesworn.dev"), "the host after the @ is where the connection goes")
        assertFalse(isForgeSwornHost("https://blossom.ditto.pub"))
    }

    @Test fun `anything that does not parse is not a ForgeSworn host`() {
        assertFalse(isForgeSwornHost(""))
        assertFalse(isForgeSwornHost("not a url"))
        assertFalse(isForgeSwornHost("forgesworn.dev"))
        assertFalse(isForgeSwornHost("https://"))
        assertFalse(isForgeSwornHost("%%%"))
    }

    @Test fun `the public list never names a ForgeSworn host and every origin is already canonical`() {
        assertTrue(PUBLIC_FILE_SERVERS.isNotEmpty())
        for (server in PUBLIC_FILE_SERVERS) {
            assertFalse(isForgeSwornHost(server.origin), server.origin)
            assertEquals(server.origin, mediaStorageOrigin(server.origin))
            assertTrue(server.operator.isNotBlank())
            assertTrue(server.maxBytes > 0)
            assertTrue(server.checked.matches(Regex("""\d{4}-\d{2}-\d{2}""")), server.checked)
        }
        // The web's list, in the web's order (its app/src/public-file-servers.ts).
        assertEquals(listOf("https://blossom.ditto.pub", "https://blossom.data.haus", "https://mibo.nostria.app"), PUBLIC_FILE_SERVERS.map { it.origin })
        assertTrue(PUBLIC_FILE_SERVERS.none { it.origin in RETIRED_PUBLIC_FILE_SERVERS })
    }

    @Test fun `a public server reads as its host, its operator and its largest file`() {
        assertEquals(listOf(
            "A public server at blossom.ditto.pub, run by Soapbox. Files up to 256 MB.",
            "A public server at blossom.data.haus, run by psic4t. Files up to 256 MB.",
            "A public server at mibo.nostria.app, run by Nostria. Files up to 19 MB."), PUBLIC_FILE_SERVERS.map { it.detail() })
    }

    @Test fun `new consents are written as version 2`() {
        assertEquals(2, MEDIA_STORAGE_DISCLOSURE)
        assertEquals("https://github.com/forgesworn/kithmoot/blob/main/docs/run-your-own.md#files", RUN_YOUR_OWN_FILES_URL)
    }

    @Test fun `a version 1 consent to a ForgeSworn server is not honoured and one to any other server is`() {
        assertNull(rememberedMediaStorage("https://kithmoot.forgesworn.dev", 1))
        assertNull(rememberedMediaStorage("https://KITHMOOT.forgesworn.dev/", 1))
        assertNull(rememberedMediaStorage("https://kithmoot.forgesworn.dev.", 1))
        assertNull(rememberedMediaStorage("https://files.kithmoot.app", 1))
        assertEquals("https://files.example", rememberedMediaStorage("https://files.example", 1))
        assertEquals("https://blossom.ditto.pub", rememberedMediaStorage("https://blossom.ditto.pub", 1))
    }

    @Test fun `no consent to a ForgeSworn server is honoured, whichever version wrote it`() {
        assertNull(rememberedMediaStorage("https://kithmoot.forgesworn.dev", 2))
        assertNull(rememberedMediaStorage("https://KITHMOOT.forgesworn.dev/", 2))
        assertEquals("https://files.example", rememberedMediaStorage("https://files.example", 2))
    }

    @Test fun `a ForgeSworn server cannot be chosen, and any other HTTPS server can`() {
        for (origin in listOf("https://kithmoot.forgesworn.dev", "https://shelter.forgesworn.dev/", "https://files.kithmoot.app")) {
            assertEquals(FORGESWORN_STORAGE_CLOSED, assertFailsWith<IllegalArgumentException> { chosenMediaStorage(origin) }.message)
        }
        assertEquals("https://blossom.ditto.pub", chosenMediaStorage("https://blossom.ditto.pub/"))
        assertEquals("blossom.yakihonne.com no longer takes KithMoot’s encrypted files.",
            assertFailsWith<ClosedFileServerException> { chosenMediaStorage("https://blossom.yakihonne.com/") }.message)
        assertEquals("KithMoot no longer sends files to ForgeSworn’s storage.", FORGESWORN_STORAGE_CLOSED)
    }

    @Test fun `a node under a ForgeSworn name can be chosen once it let this device in, and is kept`() {
        val shelter = "https://shelter.forgesworn.dev"
        val prefs = FakePreferences()
        for (via in listOf(FileServerVia.TYPED, FileServerVia.DEFAULT)) assertFailsWith<ClosedFileServerException> { chooseFileServer(prefs, shelter, via) }
        assertFailsWith<ClosedFileServerException> { chosenMediaStorage(prefs, shelter) }
        chooseFileServer(prefs, "$shelter/", FileServerVia.WILDBLOOM)
        assertNull(retireClosedFileServer(prefs))
        assertEquals(StoredFileServer(shelter, FileServerVia.WILDBLOOM), storedFileServer(prefs))
        assertEquals(FileDestination.Server(shelter, FileServerVia.WILDBLOOM), resolveFileDestination(prefs))
        assertEquals(shelter, chosenMediaStorage(prefs, shelter))
        // Being let into one says nothing about another.
        assertFailsWith<ClosedFileServerException> { chosenMediaStorage(prefs, "https://grove.forgesworn.dev") }
    }

    @Test fun `an older consent cannot claim that a ForgeSworn node let this device in`() {
        val prefs = FakePreferences("mode" to "shared", "disclosure" to 2, "origin" to "https://shelter.forgesworn.dev", "via" to "wildbloom")
        assertNull(storedFileServer(prefs))
        assertEquals(FORGESWORN_STORAGE_CLOSED, retireClosedFileServer(prefs))
    }

    @Test fun `the shared storage that closed stays closed however it is chosen`() {
        for (origin in listOf("https://kithmoot.forgesworn.dev", "https://kithmoot.app")) {
            assertEquals(FORGESWORN_STORAGE_CLOSED, assertFailsWith<ClosedFileServerException> { chosenMediaStorage(origin, FileServerVia.WILDBLOOM) }.message)
            val prefs = FakePreferences("mode" to "shared", "disclosure" to 3, "origin" to origin, "via" to "wildbloom")
            assertNull(storedFileServer(prefs))
            assertEquals(FORGESWORN_STORAGE_CLOSED, retireClosedFileServer(prefs))
        }
        assertFailsWith<ClosedFileServerException> { chosenMediaStorage("https://blossom.yakihonne.com", FileServerVia.WILDBLOOM) }
    }

    @Test fun `no consent, an unknown version or an invalid origin is never honoured`() {
        for (origin in listOf("https://files.example", "https://kithmoot.forgesworn.dev")) {
            assertNull(rememberedMediaStorage(origin, 0))
            assertNull(rememberedMediaStorage(origin, 3))
            assertNull(rememberedMediaStorage(origin, -1))
        }
        assertNull(rememberedMediaStorage(null, 2))
        assertNull(rememberedMediaStorage("http://files.example", 2))
        assertNull(rememberedMediaStorage("not a url", 2))
        assertNull(rememberedMediaStorage("https://files.example/path", 2))
    }

    @Test fun `a consent to a ForgeSworn server is retired once, whichever version wrote it, and nothing else is touched`() {
        for (version in listOf(1, 2)) {
            val prefs = FakePreferences("origin" to "https://kithmoot.forgesworn.dev", "disclosure" to version, "other" to "kept")
            assertEquals(FORGESWORN_STORAGE_CLOSED, retireClosedFileServer(prefs))
            assertNull(prefs.getString("origin", null))
            assertEquals(0, prefs.getInt("disclosure", 0))
            assertEquals("kept", prefs.getString("other", null))
            assertNull(retireClosedFileServer(prefs), "the second call has nothing left to retire")
        }
    }

    @Test fun `a choice of another server is left alone, and an unagreed ForgeSworn one goes quietly`() {
        val other = FakePreferences("origin" to "https://files.example", "disclosure" to 1)
        assertNull(retireClosedFileServer(other))
        assertEquals("https://files.example", other.getString("origin", null))
        assertEquals(1, other.getInt("disclosure", 0))

        val unaccepted = FakePreferences("origin" to "https://kithmoot.forgesworn.dev", "disclosure" to 0)
        assertNull(retireClosedFileServer(unaccepted), "nothing had been agreed, so nothing to say")
        assertNull(unaccepted.getString("origin", null))

        assertNull(retireClosedFileServer(FakePreferences()))
        assertNull(retireClosedFileServer(FakePreferences("disclosure" to 1)))
    }

    @Test fun `an agreed choice of a public server that now refuses our files is retired with the reason`() {
        for (via in listOf("default", "typed")) {
            val prefs = FakePreferences("mode" to "shared", "disclosure" to 3, "origin" to "https://blossom.yakihonne.com", "via" to via, "other" to "kept")
            assertNull(storedFileServer(prefs))
            assertEquals("blossom.yakihonne.com no longer takes KithMoot’s encrypted files.", retireClosedFileServer(prefs))
            assertEquals(mapOf<String, Any?>("other" to "kept"), prefs.stored.toMap())
            assertNull(retireClosedFileServer(prefs))
            assertEquals(FileDestination.Default(PUBLIC_FILE_SERVERS.first().origin, PUBLIC_FILE_SERVERS.first().maxBytes), resolveFileDestination(prefs))
        }
    }

    @Test fun `a retired pair is not honoured on the next read either`() {
        val prefs = FakePreferences("origin" to "https://kithmoot.forgesworn.dev", "disclosure" to 1)
        retireClosedFileServer(prefs)
        assertNull(rememberedMediaStorage(prefs.getString("origin", null), prefs.getInt("disclosure", 0)))
    }
}
