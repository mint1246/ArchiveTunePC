package moe.rukamori.archivetune.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicBackdropContrastTest {
    @Test
    fun opaqueContrastingColorFor_returnsOpaqueBlackOnWhiteButtonWhenSurfaceIsTransparent() {
        val dynamicDark = darkColorScheme().copy(surface = Color.Transparent, background = Color.Transparent)

        val iconColor = dynamicDark.opaqueContrastingColorFor(dynamicDark.onBackground)

        assertEquals(1f, iconColor.alpha, 0.001f)
        assertEquals(Color.Black, iconColor)
        assertFalse(dynamicDark.isLightThemeSurface())
    }

    @Test
    fun opaqueContrastingColorFor_returnsOpaqueWhiteOnDarkButtonWhenLightSurfaceIsTransparent() {
        val dynamicLight = lightColorScheme().copy(surface = Color.Transparent, background = Color.Transparent)

        val iconColor = dynamicLight.opaqueContrastingColorFor(dynamicLight.onBackground)

        assertEquals(1f, iconColor.alpha, 0.001f)
        assertEquals(Color.White, iconColor)
        assertTrue(dynamicLight.isLightThemeSurface())
    }

    @Test
    fun opaqueContrastingColorFor_staysOpaqueDuringSurfaceAlphaTransition() {
        val transitioning = darkColorScheme().copy(surface = Color.Black.copy(alpha = 0.45f))

        val iconColor = transitioning.opaqueContrastingColorFor(Color.White)

        assertEquals(1f, iconColor.alpha, 0.001f)
        assertEquals(Color.Black, iconColor)
    }

    @Test
    fun opaqueContrastingColorFor_preservesOpaqueSurfaceInStandardThemes() {
        val standardDark = darkColorScheme()
        val standardLight = lightColorScheme()

        assertEquals(standardDark.surface, standardDark.opaqueContrastingColorFor(standardDark.onBackground))
        assertEquals(standardLight.surface, standardLight.opaqueContrastingColorFor(standardLight.onBackground))
        assertFalse(standardDark.isLightThemeSurface())
        assertTrue(standardLight.isLightThemeSurface())
    }
}
