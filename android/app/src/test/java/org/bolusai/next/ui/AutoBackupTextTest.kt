package org.bolusai.next.ui

import org.bolusai.backup.AutoBackupCodes
import org.bolusai.backup.AutoBackupCopy
import org.bolusai.backup.AutoBackupFailure
import org.bolusai.backup.AutoBackupState
import org.bolusai.backup.AutoBackupStateRead
import org.bolusai.backup.BackupCodes
import org.bolusai.status.StatusLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** ADR 0116: the texts of the automatic copy give the date of the last good one, the cause and since when. */
class AutoBackupTextTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private fun at(day: Int, hour: Int = 9) = ZonedDateTime.of(2026, 12, day, hour, 12, 0, 0, zone).toInstant().toEpochMilli()
    private val on = AutoBackupState().choosing("content://x", "copia.json", at(20))
    private val good = on.copy(lastGood = AutoBackupCopy(at(21), "a".repeat(64), 10))
    private val failing = good.copy(failure = AutoBackupFailure(AutoBackupCodes.PERMISSION_LOST, null, at(22), at(23)))

    private fun status(state: AutoBackupState, day: Int) = AutoBackupText.status(AutoBackupStateRead.Loaded(state), at(day), zone)

    @Test fun theLastCopyAndTheFailureCarryTheirDates() {
        assertEquals("Última copia automática: 21 dic 2026, 09:12", AutoBackupText.last(good, zone))
        assertEquals(AutoBackupText.NONE_YET, AutoBackupText.last(on, zone))
        val text = AutoBackupText.failure(requireNotNull(failing.failure), zone)
        assertTrue(text, text.startsWith("La copia falla desde el 22 dic 2026, 09:12. Android ya no deja"))
        assertTrue(text, text.endsWith("Último intento: 23 dic 2026, 09:12."))
        assertFalse("Último intento" in AutoBackupText.failure(AutoBackupFailure(AutoBackupCodes.WRITE_CUT, null, at(22), at(22)), zone))
        assertNull(AutoBackupText.kept(good, zone))
        assertEquals("La copia del 22 dic 2026, 09:12 espera dentro de Next hasta que se pueda escribir en el archivo.",
            AutoBackupText.kept(good.copy(kept = AutoBackupCopy(at(22), "b".repeat(64), 1)), zone))
        assertEquals("Última copia automática: 21 dic 2026, 09:12. " + AutoBackupText.cause(AutoBackupCodes.PERMISSION_LOST) +
            " Toca para verlo en Ajustes.", AutoBackupText.notice(failing, zone))
        assertEquals("Todavía no hay ninguna copia automática. Toca para verlo en Ajustes.", AutoBackupText.notice(on, zone))
    }

    @Test fun everyCodeHasItsOwnWordsAndAnUnknownOneIsShown() {
        val codes = AutoBackupCodes::class.java.fields.filter { it.type == String::class.java }.associate { it.name to it.get(null) as String }
        // These are states of «Estado», said there with their own line, and the outcome of a run in the technical log.
        val stated = setOf("DONE", "NONE_YET", "OVERDUE", "OFF_AFTER_RESTORE", "RUN_FAILED")
        val texts = (codes - stated).mapValues { AutoBackupText.cause(it.value) }
        texts.forEach { (name, text) -> assertFalse("$name has no text", text.startsWith("No se ha podido completar")) }
        assertEquals(texts.size, texts.values.toSet().size)
        assertEquals("No se han podido leer los datos de «Dosis de insulina».", AutoBackupText.cause(BackupCodes.EXPORT_FAILED, "insulin-doses"))
        assertEquals("No se ha podido completar: x.y", AutoBackupText.cause("x.y"))
        assertEquals(AutoBackupText.cause(AutoBackupCodes.RESTORE_BUSY), LocalBackupText.cause(AutoBackupCodes.RESTORE_BUSY, AutoBackupText.STORE_ID))
        assertEquals("Copia automática", LocalBackupText.store(AutoBackupText.STORE_ID))
    }

    @Test fun estadoNeverSaysFineForACopyThatIsNotThere() {
        assertEquals(StatusLevel.OFF, status(AutoBackupState(), 25).level)
        assertEquals(StatusLevel.ABSENT, status(on, 20).level)
        assertEquals(StatusLevel.OK, status(good, 22).level)
        assertEquals("Última copia automática: 21 dic 2026, 09:12.", status(good, 22).summary)
        status(good, 25).let {
            assertEquals(StatusLevel.WARNING, it.level)
            assertEquals(AutoBackupCodes.OVERDUE, it.code)
        }
        status(failing, 23).let {
            assertEquals(StatusLevel.WARNING, it.level)
            assertEquals(AutoBackupCodes.PERMISSION_LOST, it.code)
            assertEquals("Última copia automática: 21 dic 2026, 09:12", it.lines.first())
        }
        assertEquals(StatusLevel.ERROR, status(failing, 24).level)
        assertEquals(AutoBackupCodes.OFF_AFTER_RESTORE, status(AutoBackupState.AFTER_RESTORE, 25).code)
        assertEquals(StatusLevel.WARNING, status(good.copy(restoreMarked = true), 22).level)
        val unreadable = AutoBackupText.status(AutoBackupStateRead.Failed(AutoBackupCodes.STATE_UNREADABLE), at(25), zone)
        assertEquals(StatusLevel.ERROR, unreadable.level)
        assertEquals(AutoBackupCodes.STATE_UNREADABLE, unreadable.code)
    }

    @Test fun theWarningsAreInTheCard() {
        assertTrue("no va cifrado" in AutoBackupText.WARNING)
        assertTrue("puede leerlo" in AutoBackupText.WARNING)
        assertTrue("se pierde con el teléfono" in AutoBackupText.WARNING)
        assertTrue("3 días" in AutoBackupText.CHANNEL_ABOUT)
    }
}
