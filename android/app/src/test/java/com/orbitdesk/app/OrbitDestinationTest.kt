package com.orbitdesk.app

import com.orbitdesk.app.ui.OrbitRoute
import com.orbitdesk.app.ui.OrbitSeedCatalogProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrbitDestinationTest {
    @Test
    fun primaryBottomNavigationContainsFourDistinctRoutes() {
        val routes = OrbitRoute.primaryNavItems.map { it.route }
        assertEquals(listOf("home", "workspace", "library", "more"), routes)
        assertEquals(routes.size, routes.distinct().size)
    }

    @Test
    fun routeCatalogCoversAllTwentyProductionScreensWithoutDuplicates() {
        val all = OrbitRoute.allScreenRoutes
        assertTrue(all.size >= 20)
        assertEquals(all.size, all.distinct().size)
        assertTrue(OrbitRoute.showsPrimaryChrome(OrbitRoute.HOME))
        assertFalse(OrbitRoute.showsPrimaryChrome(OrbitRoute.SPLASH))
        assertFalse(OrbitRoute.showsPrimaryChrome(OrbitRoute.VPN_CENTER))
    }

    @Test
    fun providerCatalogListsEightAiFamiliesWithTruthfulCapabilitySplit() {
        assertEquals(8, OrbitSeedCatalogProviders.size)
        val keys = OrbitSeedCatalogProviders.map { it.key }.toSet()
        assertTrue(keys.containsAll(setOf("muse", "chatgpt", "gemini", "claude", "deepseek", "grok", "manus", "perplexity")))
        assertTrue(OrbitSeedCatalogProviders.any { it.isOfficialApi })
        assertTrue(OrbitSeedCatalogProviders.any { !it.isOfficialApi })
    }
}
