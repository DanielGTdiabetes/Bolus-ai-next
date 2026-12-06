package org.bolusai.next

import org.bolusai.next.navigation.AppNavigation
import org.bolusai.next.navigation.Destination
import org.junit.Assert.*
import org.junit.Test

class AppNavigationTest {
    @Test fun startsAtHomeAndRootBackDoesNotCreateAnotherScreen() {
        val navigation = AppNavigation()
        assertEquals(Destination.HOME, navigation.current)
        assertFalse(navigation.back())
    }

    @Test fun backReturnsToActualCallerIncludingLinksAcrossTabs() {
        val navigation = AppNavigation()
        navigation.selectTab(Destination.MORE)
        navigation.open(Destination.STATUS)
        navigation.open(Destination.DIAGNOSTICS)
        assertEquals(Destination.DIAGNOSTICS, navigation.current)
        assertTrue(navigation.back())
        assertEquals(Destination.STATUS, navigation.current)
        assertTrue(navigation.back())
        assertEquals(Destination.MORE, navigation.current)
        assertTrue(navigation.back())
        assertEquals(Destination.HOME, navigation.current)
    }

    @Test fun tabSelectionResetsOldPathAndRepeatedSelectionDoesNotGrowHistory() {
        val navigation = AppNavigation()
        navigation.open(Destination.FAVORITES)
        repeat(5) { navigation.selectTab(Destination.BOLUS) }
        assertEquals(listOf("/", "/bolus"), navigation.save())
        navigation.selectTab(Destination.HOME)
        assertFalse(navigation.canGoBack)
    }

    @Test fun savedPathRestoresScreenAndItsBackHistory() {
        val navigation = AppNavigation()
        navigation.selectTab(Destination.MORE)
        navigation.open(Destination.STATUS)
        navigation.open(Destination.DIAGNOSTICS)
        val restored = AppNavigation(navigation.save())
        assertEquals(Destination.DIAGNOSTICS, restored.current)
        restored.back()
        assertEquals(Destination.STATUS, restored.current)
        restored.back()
        assertEquals(Destination.MORE, restored.current)
    }

    @Test fun unknownOrMalformedSavedPathFallsBackToHome() {
        listOf(listOf("/", "unknown"), listOf("/bolus"), emptyList()).forEach {
            assertEquals(listOf("/"), AppNavigation(it).save())
        }
    }

    @Test fun duplicateChildDoesNotGrowStackAndHomeClearsIt() {
        val navigation = AppNavigation()
        repeat(5) { navigation.open(Destination.FAVORITES) }
        assertEquals(listOf("/", "/favorites"), navigation.save())
        navigation.open(Destination.HOME)
        assertFalse(navigation.canGoBack)
    }

    @Test fun secondaryScreensSelectTheirCorrespondingLegacyTab() {
        // Owner decision 2026-12-05: Compañero opens nothing; these are reached from «Más».
        assertEquals(Destination.MORE, Destination.FORECAST.tab)
        assertEquals(Destination.MORE, Destination.BASAL.tab)
        assertEquals(Destination.MORE, Destination.MORNING.tab)
        assertEquals(Destination.SCAN, Destination.SCALE.tab)
        assertEquals(Destination.MORE, Destination.PROFILE.tab)
        assertEquals(Destination.MORE, Destination.MANUAL.tab)
        assertEquals(5, Destination.primary.size)
        assertEquals(Destination.entries.size, Destination.entries.map { it.route }.distinct().size)
    }

    @Test fun savedRouteOfANotPortedScreenRestoresInicio() {
        // LF-018 not ported (owner decision 2026-12-06): «Aprendizaje» and «Sugerencias» are gone.
        assertTrue(Destination.entries.none { it.route == "/learning" || it.route == "/suggestions" })
        assertEquals(listOf("/"), AppNavigation(listOf("/", "/learning")).save())
        assertEquals(listOf("/"), AppNavigation(listOf("/", "/suggestions")).save())
    }
}
