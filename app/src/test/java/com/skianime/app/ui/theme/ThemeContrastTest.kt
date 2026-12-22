package com.skianime.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    @Test
    fun lightAndDarkSecondaryTextPassesOnComposedBrandSurfaces() {
        for (dark in listOf(false, true)) {
            for (glass in listOf(false, true)) {
                val scheme = appColorScheme(darkTheme = dark, glass = glass)
                val surfaces = mapOf(
                    "background" to scheme.background,
                    "surface" to scheme.surface,
                    "variant" to scheme.surfaceVariant,
                    "lowest" to scheme.surfaceContainerLowest,
                    "low" to scheme.surfaceContainerLow,
                    "container" to scheme.surfaceContainer,
                    "high" to scheme.surfaceContainerHigh,
                    "highest" to scheme.surfaceContainerHighest
                )
                for ((name, surface) in surfaces) {
                    val background = surface.compositeOver(scheme.background)
                    val contrast = contrast(scheme.onSurfaceVariant, background)
                    assertTrue("dark=$dark glass=$glass surface=$name contrast=$contrast", contrast >= 4.5)
                }
            }
        }
    }

    @Test
    fun primaryTextPassesOnLightAndDarkGlassSurfaces() {
        for (dark in listOf(false, true)) {
            val scheme = appColorScheme(darkTheme = dark, glass = true)
            val surfaces = listOf(scheme.surface, scheme.surfaceVariant, scheme.surfaceContainerHighest)
            for (surface in surfaces) {
                assertTrue(contrast(scheme.onSurface, surface.compositeOver(scheme.background)) >= 4.5)
            }
        }
    }

    private fun contrast(foreground: Color, background: Color): Double {
        val text = foreground.compositeOver(background).luminance().toDouble()
        val surface = background.luminance().toDouble()
        return (maxOf(text, surface) + 0.05) / (minOf(text, surface) + 0.05)
    }
}
