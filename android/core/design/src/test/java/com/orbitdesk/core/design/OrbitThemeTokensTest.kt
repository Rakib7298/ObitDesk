package com.orbitdesk.core.design

import com.orbitdesk.core.design.theme.CarbonDarkSemanticColors
import com.orbitdesk.core.design.theme.CreamyBlueLightSemanticColors
import com.orbitdesk.core.design.theme.OrbitRadius
import com.orbitdesk.core.design.theme.OrbitSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitThemeTokensTest {
    @Test
    fun darkAndLightThemesAreDistinctAndMarkedTruthfully() {
        assertTrue(CarbonDarkSemanticColors.isDark)
        assertFalse(CreamyBlueLightSemanticColors.isDark)
        assertNotEquals(CarbonDarkSemanticColors.canvasDeep, CreamyBlueLightSemanticColors.canvasDeep)
        assertNotEquals(CarbonDarkSemanticColors.textPrimary, CreamyBlueLightSemanticColors.textPrimary)
    }

    @Test
    fun spacingFollowsEightDpGridAndRadiiMatchSpec() {
        assertEquals(8f, OrbitSpacing.xs.value)
        assertEquals(16f, OrbitSpacing.md.value)
        assertEquals(24f, OrbitSpacing.lg.value)
        assertTrue(OrbitRadius.card.value in 18f..24f)
        assertTrue(OrbitRadius.control.value in 12f..16f)
    }
}
