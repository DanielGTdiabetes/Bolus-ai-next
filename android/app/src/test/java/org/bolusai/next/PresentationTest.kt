package org.bolusai.next

import android.content.res.Configuration
import org.bolusai.next.navigation.Destination
import org.bolusai.next.ui.ThemeChoice
import org.bolusai.next.ui.menuSections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow

/** ADR 0058: the «Más» menu without duplicates, the colour accents and the theme choice. Presentation only. */
class PresentationTest {
    @Test fun moreMenuOnlyListsWhatNoTabOrTabScreenAlreadyOpens() {
        val listed = menuSections.flatMap { section -> section.links.map { it.destination } }
        assertEquals("an entry is listed twice", listed.distinct(), listed)
        // Tabs, and what Inicio, Escanear and Bolo already link to. Compañero links nothing (owner decision 2026-12-05).
        // ADR 0126: the design of December 2026 lists Historial here too; the rest stay where they were.
        val elsewhere = Destination.primary + listOf(Destination.SCALE, Destination.FOODS, Destination.FAVORITES,
            Destination.MEALS)
        assertTrue("duplicated in «Más»: ${listed.filter { it in elsewhere }}", listed.none { it in elsewhere })
        assertEquals(setOf(Destination.MOBILE_SETTINGS, Destination.DIAGNOSTICS,
            Destination.BODY_MAP, Destination.SETTINGS, Destination.BASAL,
            Destination.SUPPLIES, Destination.PROFILE, Destination.STATUS, Destination.MANUAL,
            // ADR 0060: «Estadísticas» has no other entry.
            Destination.STATISTICS, Destination.HISTORY,
            // ADR 0061: «Resumen de la noche», out of Compañero by the owner decision of 2026-12-05.
            Destination.MORNING), listed.toSet())
        // Basal and Suministros sit with Ajustes, in the configuration group.
        val configuration = menuSections.single { Destination.SETTINGS in it.links.map { link -> link.destination } }
        assertTrue(configuration.links.map { it.destination }.containsAll(listOf(Destination.BASAL, Destination.SUPPLIES)))
        // «Comprobar ISF» only opened Ajustes; Next has it in Ajustes → Análisis (ADR 0059), not as a second entry.
        assertTrue(menuSections.flatMap { it.links }.none { it.label == R.string.check_isf })
    }

    @Test fun themeChoiceOnlyReplacesTheNightBitsAndUnknownFollowsTheSystem() {
        val system = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES
        assertEquals(system, ThemeChoice.SYSTEM.uiMode(system))
        assertEquals(Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO, ThemeChoice.LIGHT.uiMode(system))
        val day = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO
        assertEquals(Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES, ThemeChoice.DARK.uiMode(day))
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.parse(null))
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.parse("sepia"))
        ThemeChoice.entries.forEach { assertEquals(it, ThemeChoice.parse(it.name)) }
    }

    private fun palette(folder: String): Map<String, Int> {
        val root: Element = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/colors.xml")).documentElement
        val colors = root.getElementsByTagName("color")
        return (0 until colors.length).map { colors.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim().removePrefix("#").toLong(16).toInt() }
    }

    private fun luminance(rgb: Int): Double {
        fun channel(value: Int): Double = (value / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * channel(rgb shr 16 and 0xFF) + 0.7152 * channel(rgb shr 8 and 0xFF) + 0.0722 * channel(rgb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (light, dark) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test fun accentsKeepWcagAaContrastInLightAndDark() {
        val pairs = listOf("on_accent" to "accent", "accent" to "page_background", "accent" to "status_background",
            "accent" to "accent_surface", "secondary_text" to "status_background", "tone_teal" to "page_background",
            "tone_violet" to "page_background",
            // ADR 0126: every text of the redesign on the surface it is written on.
            "primary_text" to "button_surface", "primary_text" to "segment_selected", "accent" to "button_surface",
            "primary_text" to "field_background", "secondary_text" to "field_background", "danger_text" to "danger_surface",
            "primary_text" to "danger_surface", "ok_text" to "ok_background", "ok_text" to "status_background",
            "carbs_text" to "status_background", "carbs_text" to "page_background", "glucose_near" to "page_background",
            "glucose_in" to "page_background", "glucose_out" to "page_background",
            // ADR 0098: the white text of the full screen on both reds of its blink, and its buttons.
            "on_hero" to "hypo_alert_bright", "on_hero" to "hypo_alert_dark", "hypo_alert_dark" to "on_hero",
            // ADR 0103: the green of the readings in range on the chart card.
            "glucose_in" to "status_background", "glucose_near" to "status_background",
            // ADR 0103: the label of the open tab on the bar.
            "tab_selected" to "status_background")
        for (folder in listOf("values", "values-night")) {
            val colors = palette(folder)
            for ((foreground, background) in pairs) {
                val ratio = contrast(colors.getValue(foreground), colors.getValue(background))
                assertTrue("$folder $foreground on $background: $ratio", ratio >= 4.5)
            }
        }
        assertEquals(palette("values").keys, palette("values-night").keys)
    }
}
