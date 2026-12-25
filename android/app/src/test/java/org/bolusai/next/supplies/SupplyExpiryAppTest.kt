package org.bolusai.next.supplies

import org.bolusai.next.ui.ExpiryFields
import org.bolusai.next.ui.ExpiryTyped
import org.bolusai.next.ui.StartedPen
import org.bolusai.next.ui.SupplyExpiryText
import org.bolusai.next.ui.SupplyFields
import org.bolusai.next.ui.SupplyModel
import org.bolusai.next.ui.SupplyText
import org.bolusai.supplies.ExpiryDeclaration
import org.bolusai.supplies.ExpiryItem
import org.bolusai.supplies.ExpiryState
import org.bolusai.supplies.InMemorySupplyStore
import org.bolusai.supplies.InUsePeriod
import org.bolusai.supplies.SupplyAppendOutcome
import org.bolusai.supplies.SupplyClock
import org.bolusai.supplies.SupplyItem
import org.bolusai.supplies.SupplyLog
import org.bolusai.supplies.SupplyRead
import org.bolusai.supplies.SupplyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** ADR 0118: the form, the texts, the hour of the notices and their delivery. Synthetic data only; no Android. */
class SupplyExpiryAppTest {
    private class MemoryStore : ClosableSupplyStore, SupplyStore by InMemorySupplyStore() {
        override fun close() = Unit
    }

    private val madrid = ZoneId.of("Europe/Madrid")
    private val today = LocalDate.of(2026, 12, 25)
    private var next = 0
    private var now = 1_000L
    private val ids = { "e${next++}" }
    private val store = MemoryStore()
    private val log = SupplyLog(store, SupplyClock { now }, "test/1")

    private fun state() = (log.read() as SupplyRead.Available).state
    private fun declare(item: ExpiryItem, declaration: ExpiryDeclaration) =
        assertEquals(SupplyAppendOutcome.Appended, log.save(state(), emptyList(), mapOf(item to declaration), ids))

    private fun at(text: String, zone: ZoneId = madrid) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    /** The form opened from what is stored, as the screen does. */
    private fun model() = SupplyModel(store, log).apply {
        load()
        fields = SupplyText.fields(this@SupplyExpiryAppTest.state())
        expiryFields = SupplyExpiryText.fields(this@SupplyExpiryAppTest.state().expiry)
    }

    private fun SupplyModel.type(item: ExpiryItem, change: (ExpiryFields) -> ExpiryFields) {
        expiryFields = expiryFields!! + (item to change(expiryFields!!.getValue(item)))
    }

    private fun read(item: ExpiryItem, typed: ExpiryFields, stored: ExpiryDeclaration = ExpiryDeclaration.NONE) =
        SupplyExpiryText.read(item, typed, stored, today)

    @Test
    fun theStatusSaysTheDaysLeftOrTheDayItExpired() {
        val pen = ExpiryItem.RAPID_PEN_1
        assertEquals("Sin anotar", SupplyExpiryText.status(ExpiryState.EMPTY, pen, today))
        assertEquals("Sin anotar", SupplyExpiryText.status(ExpiryState.EMPTY, ExpiryItem.GLUCAGON, today))
        declare(pen, ExpiryDeclaration(lastsDays = 28))
        assertEquals("Sin anotar", SupplyExpiryText.status(state().expiry, pen, today))
        declare(pen, ExpiryDeclaration(openedDay = "2026-12-01"))
        assertEquals("Sin duración", SupplyExpiryText.status(state().expiry, pen, today))
        declare(pen, ExpiryDeclaration(openedDay = "2026-12-01", lastsDays = 28))
        fun status(day: String) = SupplyExpiryText.status(state().expiry, pen, LocalDate.parse(day))
        assertEquals("Quedan 4 días", status("2026-12-25"))
        assertEquals("Queda 1 día", status("2026-12-28"))
        assertEquals("Caduca hoy", status("2026-12-29"))
        assertEquals("Caducó el 29/12", status("2026-12-30"))
        assertEquals("Caducó el 29/12/2026", status("2027-01-01"))
        assertEquals("Quedan 4 días · caduca el 29/12", SupplyExpiryText.detail(state().expiry, pen, today))
        assertEquals("Caduca hoy", SupplyExpiryText.detail(state().expiry, pen, LocalDate.of(2026, 12, 29)))
        assertFalse(SupplyExpiryText.due(state().expiry, pen, LocalDate.of(2026, 12, 28)))
        assertTrue(SupplyExpiryText.due(state().expiry, pen, LocalDate.of(2026, 12, 29)))
        assertFalse(SupplyExpiryText.due(state().expiry, ExpiryItem.BASAL_PEN, today))
    }

    @Test
    fun theNoticeNamesTheItemAndItsDatesAndNothingElse() {
        val opened = ExpiryDeclaration(label = "Azul", openedDay = "2026-12-01", lastsDays = 28)
        val texts = listOf(
            SupplyExpiryText.notice(ExpiryItem.RAPID_PEN_1, opened, today) to
                "Insulina rápida «Azul», abierta el 01/12/2026, caduca el 29/12/2026",
            SupplyExpiryText.notice(ExpiryItem.RAPID_PEN_2, opened.copy(label = null), today) to
                "Insulina rápida 2, abierta el 01/12/2026, caduca el 29/12/2026",
            SupplyExpiryText.notice(ExpiryItem.BASAL_PEN, opened.copy(label = null, lastsDays = 42), today) to
                "Insulina basal, abierta el 01/12/2026, caduca el 12/01/2027",
            SupplyExpiryText.notice(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2028-02-29", quantity = 1), today) to
                "Glucagón, caduca el 29/02/2028",
            SupplyExpiryText.notice(ExpiryItem.KETONE_STRIPS, ExpiryDeclaration(expiresDay = "2027-08-31"), today) to
                "Tiras de cetonas, caduca el 31/08/2027",
        )
        val late = listOf(
            SupplyExpiryText.notice(ExpiryItem.RAPID_PEN_1, opened, LocalDate.of(2026, 12, 30)) to
                "Insulina rápida «Azul», abierta el 01/12/2026, caducó el 29/12",
            SupplyExpiryText.notice(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2026-12-31"), LocalDate.of(2027, 1, 2)) to
                "Glucagón, caducó el 31/12/2026",
            SupplyExpiryText.notice(ExpiryItem.RAPID_PEN_1, opened, LocalDate.of(2026, 12, 29)) to
                "Insulina rápida «Azul», abierta el 01/12/2026, caduca el 29/12/2026",
        )
        (texts + late).forEach { (text, expected) ->
            assertEquals(expected, text)
            assertFalse(text, Regex("(?i)\\bU\\b|unidad|dosis|puedes|sigue|usa|tira la|cambia").containsMatchIn(text))
        }
    }

    @Test
    fun theFormAcceptsOnlyDaysOfTheCalendarAndWholeNumbers() {
        val pen = ExpiryItem.RAPID_PEN_1
        fun code(item: ExpiryItem, typed: ExpiryFields) = (read(item, typed) as ExpiryTyped.Invalid).code
        assertEquals(ExpiryTyped.Declared(ExpiryDeclaration.NONE), read(pen, ExpiryFields()))
        assertEquals(ExpiryTyped.Declared(ExpiryDeclaration("Azul", "2026-12-01", 28, noticeDays = 3)),
            read(pen, ExpiryFields(label = " Azul ", opened = "1/12/2026", lasts = "28", notice = "3")))
        assertEquals(ExpiryTyped.Declared(ExpiryDeclaration(expiresDay = "2028-02-29", quantity = 0, noticeDays = 0)),
            read(ExpiryItem.GLUCAGON, ExpiryFields(expires = "29/02/2028", quantity = "0", notice = "0")))
        for (bad in listOf("29/02/2027", "31/04/2027", "31/02/2027", "2026-12-01", "01/12/26", "12/2026", "hoy")) {
            assertEquals(bad, SupplyExpiryText.EXPIRES_INVALID, code(ExpiryItem.GLUCAGON, ExpiryFields(expires = bad)))
            assertEquals(bad, SupplyExpiryText.OPENED_INVALID, code(pen, ExpiryFields(opened = bad)))
        }
        for (bad in listOf("0", "-1", "2,5", "28 días", "10000", "٢٨")) {
            assertEquals(bad, SupplyExpiryText.LASTS_INVALID, code(pen, ExpiryFields(lasts = bad)))
        }
        assertEquals(SupplyExpiryText.NOTICE_INVALID, code(pen, ExpiryFields(notice = "x")))
        assertEquals(SupplyExpiryText.AMOUNT_INVALID, code(ExpiryItem.GLUCAGON, ExpiryFields(quantity = "1,5")))
        // Every stored value reads back as itself.
        val stored = ExpiryDeclaration("Azul", "2026-12-01", 28, noticeDays = 3)
        assertEquals(ExpiryTyped.Declared(stored), read(pen, SupplyExpiryText.fields(stored), stored))
    }

    @Test
    fun anOpeningAfterTodayIsRefusedUnlessItIsTheStoredOne() {
        val tomorrow = ExpiryFields(opened = "26/12/2026", lasts = "28")
        assertEquals(ExpiryTyped.Invalid(SupplyExpiryText.OPENED_LATER), read(ExpiryItem.BASAL_PEN, tomorrow))
        // Opened on the 26th in Tokyo and saved again on the 25th in America: what was noted stays.
        val stored = ExpiryDeclaration(openedDay = "2026-12-26", lastsDays = 28)
        assertEquals(ExpiryTyped.Declared(stored), read(ExpiryItem.BASAL_PEN, tomorrow, stored))
    }

    @Test
    fun oneGuardarStoresTheCountsAndTheDates() {
        val model = model()
        model.fields = model.fields!! + (SupplyItem.NEEDLES to SupplyFields("21", "20"))
        model.type(ExpiryItem.RAPID_PEN_1) { it.copy(label = "Azul", opened = "01/12/2026", lasts = "28") }
        model.type(ExpiryItem.GLUCAGON) { it.copy(expires = "31/08/2027", quantity = "2") }
        model.save(today, ids)
        assertTrue(model.saved)
        assertNull(model.rejection)
        assertEquals("Agujas: 21 · aviso con menos de 20", SupplyText.status(state(), SupplyItem.NEEDLES))
        assertEquals(ExpiryDeclaration("Azul", "2026-12-01", 28), state().expiry.of(ExpiryItem.RAPID_PEN_1))
        assertEquals(ExpiryDeclaration.NONE, state().expiry.of(ExpiryItem.RAPID_PEN_2))
        assertEquals(2, state().expiry.events.size)
    }

    @Test
    fun aWrongDateStoresNothingAndSaysWhichItem() {
        val model = model()
        model.fields = model.fields!! + (SupplyItem.NEEDLES to SupplyFields("21", "20"))
        model.type(ExpiryItem.GLUCAGON) { it.copy(expires = "31/02/2027") }
        model.save(today, ids)
        assertFalse(model.saved)
        assertEquals(SupplyExpiryText.EXPIRES_INVALID, model.rejection)
        assertEquals(ExpiryItem.GLUCAGON, model.rejectedItem)
        assertTrue(ExpiryItem.GLUCAGON in model.openItems)
        assertEquals("31/02/2027", model.expiryFields!!.getValue(ExpiryItem.GLUCAGON).expires)
        assertNull(state().stock(SupplyItem.NEEDLES).quantity)
        assertEquals("Escribe la fecha de caducidad como dd/mm/aaaa (supplies.form.expires_invalid).",
            SupplyExpiryText.rejected(SupplyExpiryText.EXPIRES_INVALID))
        // «Nueva, abierta hoy» of another item clears that message and leaves the wrong date to correct.
        model.startNew(ExpiryItem.BASAL_PEN, today, ids)
        assertNull(model.rejection)
        assertNull(model.rejectedItem)
        assertEquals("31/02/2027", model.expiryFields!!.getValue(ExpiryItem.GLUCAGON).expires)
        model.save(today, ids)
        assertEquals(SupplyExpiryText.EXPIRES_INVALID, model.rejection)
        // The needles keep their own reasons.
        assertEquals(SupplyText.rejected(SupplyText.QUANTITY_REQUIRED), SupplyExpiryText.rejected(SupplyText.QUANTITY_REQUIRED))
    }

    @Test
    fun aNewOneOpenedTodayKeepsTheDurationWithOnePress() {
        declare(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration("Azul", "2026-11-20", 28, noticeDays = 2))
        val model = model()
        // Something else is half typed: it stays typed and is not stored.
        model.type(ExpiryItem.GLUCAGON) { it.copy(expires = "31/08/2027") }
        model.startNew(ExpiryItem.RAPID_PEN_1, today, ids)
        assertEquals(StartedPen(ExpiryItem.RAPID_PEN_1, null), model.started)
        assertEquals(ExpiryDeclaration("Azul", "2026-12-25", 28, noticeDays = 2), state().expiry.of(ExpiryItem.RAPID_PEN_1))
        assertEquals("25/12/2026", model.expiryFields!!.getValue(ExpiryItem.RAPID_PEN_1).opened)
        assertEquals("31/08/2027", model.expiryFields!!.getValue(ExpiryItem.GLUCAGON).expires)
        assertEquals(ExpiryDeclaration.NONE, state().expiry.of(ExpiryItem.GLUCAGON))
        // The other pen is not touched, and a second press the same day adds nothing.
        assertEquals(ExpiryDeclaration.NONE, state().expiry.of(ExpiryItem.RAPID_PEN_2))
        val events = state().expiry.events.size
        model.startNew(ExpiryItem.RAPID_PEN_1, today, ids)
        assertEquals(events, state().expiry.events.size)
        // Without a duration none is supposed.
        model.startNew(ExpiryItem.BASAL_PEN, today, ids)
        assertEquals("Sin duración", SupplyExpiryText.status(state().expiry, ExpiryItem.BASAL_PEN, today))
        // A duration that cannot be read stores nothing.
        model.type(ExpiryItem.RAPID_PEN_2) { it.copy(lasts = "0") }
        model.startNew(ExpiryItem.RAPID_PEN_2, today, ids)
        assertEquals(StartedPen(ExpiryItem.RAPID_PEN_2, SupplyExpiryText.LASTS_INVALID), model.started)
        assertEquals(ExpiryDeclaration.NONE, state().expiry.of(ExpiryItem.RAPID_PEN_2))
    }

    @Test
    fun theLeafletButtonsSayTheirProductAndTemperature() {
        assertEquals("NovoRapid Penfill: 28 días, por debajo de 30 °C", SupplyExpiryText.offer(InUsePeriod.NOVORAPID_PENFILL))
        assertEquals("Toujeo: 42 días, por debajo de 30 °C", SupplyExpiryText.offer(InUsePeriod.TOUJEO))
        // An empty form proposes no duration by itself.
        assertTrue(SupplyExpiryText.fields(ExpiryState.EMPTY).values.all { it == ExpiryFields() })
    }

    @Test
    fun theAlarmIsAtNineOfTheWallClockAcrossSummerTime() {
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-03-28"))
        fun plan(text: String, zone: ZoneId = madrid) = SupplyExpirySchedule.of(at(text, zone), zone, state().expiry)
        // The clocks go forward on 2027-03-28 and back on 2027-10-31 in Madrid.
        assertEquals(at("2027-03-28T09:00"), plan("2027-03-27T23:30").nextAlarmMs)
        assertEquals(9.5 * 3_600_000, (at("2027-03-28T09:00") - at("2027-03-27T22:30")).toDouble(), 0.0)
        assertEquals(emptyList<ExpiryItem>(), plan("2027-03-28T08:59").notifyNow)
        assertEquals(listOf(ExpiryItem.GLUCAGON), plan("2027-03-28T09:00").notifyNow)
        assertEquals(listOf(ExpiryItem.GLUCAGON), plan("2027-03-28T23:59").notifyNow)
        // Not given that day: a late one waits for the hour of the next.
        assertEquals(SupplyExpirySchedule("2027-03-29", emptyList(), at("2027-03-29T09:00"), at("2027-03-30T09:00")),
            plan("2027-03-29T00:00"))
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-10-31", noticeDays = 1))
        assertEquals(at("2027-10-31T09:00"), plan("2027-10-30T09:00").nextAlarmMs)
        assertEquals(25 * 3_600_000L, plan("2027-10-30T09:00").nextAlarmMs!! - at("2027-10-30T09:00"))
    }

    @Test
    fun aChangeOfTimeZoneMovesNoDateAndNeitherLosesNorRepeatsTheDay() {
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-05-10"))
        val honolulu = ZoneId.of("Pacific/Honolulu")
        val tokyo = ZoneId.of("Asia/Tokyo")
        // The alarm set in Madrid fires on the 9th in Honolulu: it is not the day yet, and it is set for nine there.
        val alarm = at("2027-05-10T09:00")
        val west = SupplyExpirySchedule.of(alarm, honolulu, state().expiry)
        assertEquals("2027-05-09", west.today)
        assertEquals(emptyList<ExpiryItem>(), west.notifyNow)
        assertEquals(at("2027-05-10T09:00", honolulu), west.nextAlarmMs)
        // In Tokyo it is already the afternoon of the 10th: it is given there.
        assertEquals(listOf(ExpiryItem.GLUCAGON), SupplyExpirySchedule.of(alarm, tokyo, state().expiry).notifyNow)
        // Given in Madrid, the same local day in Honolulu does not repeat it.
        val given = mutableListOf<ExpiryItem>()
        SupplyExpiryDelivery.run(alarm, madrid, log, true) { item, _, _ -> given += item }
        SupplyExpiryDelivery.run(at("2027-05-10T09:00", honolulu), honolulu, log, true) { item, _, _ -> given += item }
        assertEquals(listOf(ExpiryItem.GLUCAGON), given)
        assertEquals("2027-05-10", state().expiry.of(ExpiryItem.GLUCAGON).dueDay)
    }

    @Test
    fun eachNoticeIsRecordedBeforeItIsShownAndOncePerDay() {
        declare(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration("Azul", "2026-12-01", 28, noticeDays = 1))
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2026-12-28"))
        val shown = mutableListOf<String>()
        fun run(text: String, allowed: Boolean = true) = SupplyExpiryDelivery.run(at(text), madrid, log, allowed) { item, declared, day ->
            assertTrue(state().expiry.noticedOn(item, text.take(10)))
            shown += SupplyExpiryText.notice(item, declared, day)
        }!!
        assertEquals(at("2026-12-28T09:00"), run("2026-12-27T12:00").nextAlarmMs)
        assertEquals(emptyList<String>(), shown)
        // With the notifications off nothing is recorded: it is given if they are allowed that day.
        val off = run("2026-12-28T09:05", allowed = false)
        assertEquals(listOf(ExpiryItem.RAPID_PEN_1, ExpiryItem.GLUCAGON), off.waiting)
        assertEquals(emptyList<String>(), shown)
        assertEquals(at("2026-12-29T09:00"), run("2026-12-28T10:00").nextAlarmMs)
        assertEquals(2, shown.size)
        assertEquals(emptyList<ExpiryItem>(), run("2026-12-28T18:00").given)
        val last = run("2026-12-29T09:00")
        assertEquals(listOf(ExpiryItem.RAPID_PEN_1), last.given)
        assertNull(last.nextAlarmMs)
        assertNull(last.failure)
        assertEquals(emptyList<ExpiryItem>(), run("2026-12-30T09:00").given)
    }

    @Test
    fun aNoticeMissedWithTheNotificationsOffComesOnceWhenTheyAreAllowed() {
        now = at("2026-12-20T12:00")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2026-12-28"))
        val shown = mutableListOf<String>()
        fun run(text: String, allowed: Boolean) = SupplyExpiryDelivery.run(at(text), madrid, log, allowed) { item, declared, day ->
            shown += SupplyExpiryText.notice(item, declared, day)
        }!!
        // Off on the day and after it: nothing is recorded and it is tried again every day.
        assertEquals(at("2026-12-29T09:00"), run("2026-12-28T09:00", false).nextAlarmMs)
        assertEquals(at("2026-12-31T09:00"), run("2026-12-30T09:00", false).nextAlarmMs)
        assertEquals(1, state().expiry.events.size)
        // Allowed again before the hour, it waits for it.
        assertEquals(at("2026-12-31T09:00"), run("2026-12-31T08:00", true).nextAlarmMs)
        assertEquals(emptyList<String>(), shown)
        assertNull(run("2026-12-31T22:15", true).nextAlarmMs)
        assertEquals(listOf("Glucagón, caducó el 28/12"), shown)
        for (day in listOf("2026-12-31T23:00", "2027-01-01T09:00")) assertNull(run(day, true).nextAlarmMs)
        assertEquals(1, shown.size)
    }

    @Test
    fun aNewPenBeforeTheLateNoticeCancelsIt() {
        now = at("2026-12-01T12:00")
        declare(ExpiryItem.RAPID_PEN_1, ExpiryDeclaration("Azul", "2026-12-01", 20))
        now = at("2026-12-25T08:00")
        assertEquals(listOf(ExpiryItem.RAPID_PEN_1),
            SupplyExpirySchedule.of(at("2026-12-25T09:00"), madrid, state().expiry).notifyNow)
        model().startNew(ExpiryItem.RAPID_PEN_1, today, ids)
        val run = SupplyExpiryDelivery.run(at("2026-12-25T09:00"), madrid, log, true) { _, _, _ -> error("shown") }!!
        assertEquals(at("2027-01-14T09:00"), run.nextAlarmMs)
    }

    @Test
    fun aDateTypedOnTheDayOrAfterItHasNoLateNoticeInTheZoneOfThePhone() {
        // 23:30 of the 27th in Madrid: before the 28th there, already the 28th in Tokyo.
        now = at("2026-12-27T23:30")
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2026-12-28"))
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(listOf(ExpiryItem.GLUCAGON),
            SupplyExpirySchedule.of(at("2026-12-29T10:00"), madrid, state().expiry).notifyNow)
        assertEquals(emptyList<ExpiryItem>(),
            SupplyExpirySchedule.of(at("2026-12-29T10:00", tokyo), tokyo, state().expiry).notifyNow)
    }

    @Test
    fun aReadingOpensNothingWhileNothingCanBeDue() {
        val checked = at("2026-12-25T12:00")
        val next = at("2026-12-28T09:00")
        val memory = SupplyExpiryMemory(checked, madrid, next, waiting = false)
        assertTrue(memory.nothingDue(checked, madrid, true))
        assertTrue(memory.nothingDue(next - 1, madrid, true))
        assertFalse(memory.nothingDue(next, madrid, true))
        // The clock went back, or the phone travelled: the days are counted again.
        assertFalse(memory.nothingDue(checked - 1, madrid, true))
        assertFalse(memory.nothingDue(checked + 1, ZoneId.of("Asia/Tokyo"), true))
        assertTrue(memory.copy(nextMs = null).nothingDue(next * 2, madrid, true))
        // Waiting for the notifications: closed while they are off, looked at as soon as they are allowed.
        assertTrue(memory.copy(waiting = true).nothingDue(checked + 1, madrid, false))
        assertFalse(memory.copy(waiting = true).nothingDue(checked + 1, madrid, true))
    }

    @Test
    fun aStoreThatCannotBeReadGivesNoNotice() {
        val failing = SupplyLog(UnavailableSupplyStore, SupplyClock { 1L }, "test/1")
        assertNull(SupplyExpiryDelivery.run(at("2026-12-28T10:00"), madrid, failing, true) { _, _, _ -> error("shown") })
    }

    @Test
    fun estadoListsWhatIsWatchedWithoutThePersonsNames() {
        assertNull(SupplyExpiryText.watched(state().expiry))
        declare(ExpiryItem.RAPID_PEN_2, ExpiryDeclaration("Azul", "2026-12-01", 28))
        declare(ExpiryItem.GLUCAGON, ExpiryDeclaration(expiresDay = "2027-08-31"))
        declare(ExpiryItem.BASAL_PEN, ExpiryDeclaration(openedDay = "2026-12-01"))
        assertEquals("insulina rápida 2, glucagón", SupplyExpiryText.watched(state().expiry))
    }
}
