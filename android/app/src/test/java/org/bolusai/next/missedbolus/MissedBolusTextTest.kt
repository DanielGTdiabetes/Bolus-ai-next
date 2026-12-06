package org.bolusai.next.missedbolus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0086: the notice only says what is noted and asks to check; it never proposes or computes a dose. */
class MissedBolusTextTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun at(day: Int, hour: Int, minute: Int) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun theNoticeSaysTheMealItsHourAndAsksToCheck() {
        assertEquals("Comida de 45 g de hidratos a las 14:05 sin dosis anotada. Comprueba si ya te pusiste la insulina. " +
            "Una dosis puesta antes de comer y anotada aparte no se tiene en cuenta en este aviso.",
            MissedBolusText.notice("45", at(6, 14, 5), at(6, 14, 35), zone))
    }

    @Test fun aDecimalAmountUsesACommaAndAnotherDaySaysItsDate() {
        assertEquals("Comida de 15,5 g de hidratos del 5/12 a las 23:50 sin dosis anotada. Comprueba si ya te pusiste la " +
            "insulina. Una dosis puesta antes de comer y anotada aparte no se tiene en cuenta en este aviso.",
            MissedBolusText.notice("15.5", at(5, 23, 50), at(6, 0, 20), zone))
    }

    @Test fun theChannelStatesTheOwnersFigures() {
        assertEquals("Aviso 30 minutos después de una comida de 15 g de hidratos o más que no tiene ninguna dosis anotada.",
            MissedBolusText.CHANNEL_ABOUT)
        assertEquals("30 min después de una comida de 15 g o más sin dosis anotada", MissedBolusText.STATUS)
    }

    @Test fun noTextProposesADoseOrTellsToInject() {
        val texts = listOf(MissedBolusText.TITLE, MissedBolusText.CHANNEL_NAME, MissedBolusText.CHANNEL_ABOUT,
            MissedBolusText.STATUS, MissedBolusText.NEXT_RUN, MissedBolusText.notice("80", at(6, 13, 0), at(6, 13, 30), zone))
        for (text in texts) {
            val lower = text.lowercase()
            for (word in listOf(" u ", "unidad", "ponte", "pínchate", "inyecta", "calcula", "bolo", "legacy", "bolus_ai", "hermes")) {
                assertFalse("$word in «$text»", lower.contains(word))
            }
        }
    }
}
