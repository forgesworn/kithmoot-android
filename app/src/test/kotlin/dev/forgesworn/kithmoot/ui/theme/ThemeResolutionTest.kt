package dev.forgesworn.kithmoot.ui.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ThemeResolutionTest {
    @Test fun `system follows the phone's dark setting`() {
        assertSame(Dark, resolveTheme(Appearance.SYSTEM, Palette.STANDARD, systemDark = true, highContrastText = false).values)
        assertSame(Light, resolveTheme(Appearance.SYSTEM, Palette.STANDARD, systemDark = false, highContrastText = false).values)
    }

    @Test fun `light and dark ignore the phone's dark setting and still take the contrast bump`() {
        assertSame(Dark, resolveTheme(Appearance.DARK, Palette.STANDARD, systemDark = false, highContrastText = false).values)
        assertSame(Light, resolveTheme(Appearance.LIGHT, Palette.STANDARD, systemDark = true, highContrastText = false).values)
        assertSame(DarkMoreContrast, resolveTheme(Appearance.DARK, Palette.STANDARD, systemDark = false, highContrastText = true).values)
        assertSame(LightMoreContrastBlueYellow, resolveTheme(Appearance.LIGHT, Palette.BLUE_YELLOW, systemDark = true, highContrastText = true).values)
    }

    @Test fun `the high contrast themes ignore both phone settings`() {
        for (systemDark in listOf(true, false)) for (more in listOf(true, false)) {
            val dark = resolveTheme(Appearance.CONTRAST_DARK, Palette.STANDARD, systemDark, more)
            val light = resolveTheme(Appearance.CONTRAST_LIGHT, Palette.BLUE_YELLOW, systemDark, more)
            assertSame(ContrastDark, dark.values)
            assertSame(ContrastLightBlueYellow, light.values)
            assertTrue(dark.dark && dark.highContrast)
            assertFalse(light.dark)
            assertTrue(light.highContrast)
        }
    }

    @Test fun `the palette changes the meaning colours over every appearance`() {
        for (appearance in Appearance.entries) {
            val standard = resolveTheme(appearance, Palette.STANDARD, systemDark = true, highContrastText = false).values
            val blue = resolveTheme(appearance, Palette.BLUE_YELLOW, systemDark = true, highContrastText = false).values
            assertEquals(standard.bg, blue.bg, "$appearance keeps its grounds")
            assertFalse(standard.ok == blue.ok, "$appearance changes ok")
        }
    }
}
