package ai.andmore.ui

import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun legacyModeSurvivesUntilAnExplicitChoice() {
        assertNull(Appearance().mode)
        assertTrue(AppearanceMode.fromLegacy("深色").isDark(false))
        assertFalse(AppearanceMode.fromLegacy("浅色").isDark(true))
        assertTrue(AppearanceMode.fromLegacy("系统").isDark(true))
        assertFalse(AppearanceMode.fromLegacy("unknown").isDark(false))
    }

    @Test fun extremeAndMalformedPreferenceValuesStayInsideSafeBounds() {
        val config = Appearance(opacity = -.8f, radius = 100f, font = Float.NaN, blur = Float.POSITIVE_INFINITY,
            motion = 4f, accent = -1, background = 0x1000000, wallpaper = "../original.jpg").sanitized()
        assertEquals(.72f, config.opacity, .001f)
        assertEquals(28f, config.radius, .001f)
        assertEquals(1f, config.font, .001f)
        assertEquals(12f, config.blur, .001f)
        assertEquals(1f, config.motion, .001f)
        assertNull(config.accent)
        assertNull(config.background)
        assertNull(config.wallpaper)
        assertEquals("ambient-01234567-89ab-cdef-0123-456789abcdef.jpg",
            Appearance(wallpaper = "ambient-01234567-89ab-cdef-0123-456789abcdef.jpg").sanitized().wallpaper)
    }

    @Test fun acceptsOnlySixHexDigitsForCustomColors() {
        assertEquals(0xa7c8f8, parseThemeRgb(" #a7C8F8 "))
        assertEquals("#00B4FF", themeHex(0x00b4ff))
        listOf("", "fff", "12!456", "aaaabbbb", "##123456", "+12345", "0x1234").forEach {
            assertNull(parseThemeRgb(it))
        }
    }

    @Test fun customAccentsRemainReadableAgainstBothTheSurfaceAndButtons() {
        val testColors = listOf(0x000000, 0xffffff, 0xff0000, 0xffee00, 0x020047, 0x00f791, 0x777777) +
            ThemePreset.entries.map { it.rgb }
        for ((dark, face, onButton) in listOf(Triple(false, 0xf8fbff, 0xffffff), Triple(true, 0x121c2c, 0x091426))) {
            for (rgb in testColors) {
                val adjusted = accessibleThemeAccent(rgb, dark, face, onButton)
                assertTrue("surface ${themeHex(rgb)} dark=$dark", contrastTheme(adjusted, face) >= 4.5)
                assertTrue("button ${themeHex(rgb)} dark=$dark", contrastTheme(adjusted, onButton) >= 4.5)
            }
        }
    }

    @Test fun arbitraryBackgroundsPreserveEnoughContrastForLabels() {
        assertEquals(0xe8f1ff, accessibleThemeBackground(0xe8f1ff, false, 0x42566d))
        assertEquals(0x111b2b, accessibleThemeBackground(0x111b2b, true, 0xb5c5db))
        assertTrue(contrastTheme(accessibleThemeBackground(0x100505, false, 0x42566d), 0x42566d) >= 6.5)
        assertTrue(contrastTheme(accessibleThemeBackground(0xfffbe0, true, 0xb5c5db), 0xb5c5db) >= 6.5)
    }

    @Test fun constrainedDevicesUseMinimalWithoutChangingTheSavedStyle() {
        assertEquals(MaterialStyle.MINIMAL, resolvedMaterial(MaterialStyle.GLASS, true))
        assertEquals(MaterialStyle.GLASS, resolvedMaterial(MaterialStyle.GLASS, false))
        assertEquals(MaterialStyle.SOLID, resolvedMaterial(MaterialStyle.SOLID, true))
    }
}
