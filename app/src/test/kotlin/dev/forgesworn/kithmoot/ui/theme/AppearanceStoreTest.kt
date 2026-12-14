package dev.forgesworn.kithmoot.ui.theme

import android.content.SharedPreferences
import dev.forgesworn.kithmoot.session.FakePreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Wraps the fake and records which editor calls were made, so "remove, never write" is checked. */
private class Recording(private val inner: FakePreferences = FakePreferences()) : SharedPreferences by inner {
    val calls = mutableListOf<String>()
    val stored get() = inner.stored
    override fun edit(): SharedPreferences.Editor {
        val real = inner.edit()
        return object : SharedPreferences.Editor by real {
            override fun putString(key: String, value: String?): SharedPreferences.Editor { calls += "put $key=$value"; return real.putString(key, value) }
            override fun remove(key: String): SharedPreferences.Editor { calls += "remove $key"; return real.remove(key) }
        }
    }
}

class AppearanceStoreTest {
    @Test fun `nothing stored loads as system and standard`() {
        val prefs = Recording()
        assertEquals(Appearance.SYSTEM, Appearance.load(prefs))
        assertEquals(Palette.STANDARD, Palette.load(prefs))
        assertTrue(prefs.calls.isEmpty(), "loading must not write")
    }

    @Test fun `each choice is stored as its word and not its enum name`() {
        val prefs = Recording()
        val expected = mapOf(
            Appearance.LIGHT to "light", Appearance.DARK to "dark",
            Appearance.CONTRAST_LIGHT to "contrast-light", Appearance.CONTRAST_DARK to "contrast-dark",
        )
        for ((choice, word) in expected) {
            Appearance.save(prefs, choice)
            assertEquals(word, prefs.stored["appearance"])
            assertEquals(choice, Appearance.load(prefs))
        }
        Palette.save(prefs, Palette.BLUE_YELLOW)
        assertEquals("blue-yellow", prefs.stored["palette"])
        assertEquals(Palette.BLUE_YELLOW, Palette.load(prefs))
    }

    @Test fun `choosing system or standard removes the key and never writes a word for it`() {
        val prefs = Recording()
        Appearance.save(prefs, Appearance.DARK)
        Palette.save(prefs, Palette.BLUE_YELLOW)
        prefs.calls.clear()

        Appearance.save(prefs, Appearance.SYSTEM)
        Palette.save(prefs, Palette.STANDARD)

        assertEquals(listOf("remove appearance", "remove palette"), prefs.calls)
        assertFalse("appearance" in prefs.stored)
        assertFalse("palette" in prefs.stored)
        assertFalse(prefs.stored.values.any { it == "system" || it == "standard" })
    }

    @Test fun `an unknown stored value falls back and enum names are not accepted`() {
        val prefs = Recording(FakePreferences("appearance" to "CONTRAST_DARK", "palette" to "BLUE_YELLOW"))
        assertEquals(Appearance.SYSTEM, Appearance.load(prefs))
        assertEquals(Palette.STANDARD, Palette.load(prefs))
        assertEquals(Appearance.SYSTEM, Appearance.fromStored("system"))
        assertEquals(Palette.STANDARD, Palette.fromStored("standard"))
        assertEquals(Appearance.SYSTEM, Appearance.fromStored(null))
    }

    @Test fun `the two choices are independent keys in the display file`() {
        val prefs = Recording()
        Appearance.save(prefs, Appearance.LIGHT)
        Palette.save(prefs, Palette.BLUE_YELLOW)
        Appearance.save(prefs, Appearance.SYSTEM)
        assertEquals(Palette.BLUE_YELLOW, Palette.load(prefs))
        assertEquals("kithmoot.display", Appearance.PREFS)
    }
}
