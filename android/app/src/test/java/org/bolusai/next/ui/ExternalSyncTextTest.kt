package org.bolusai.next.ui

import org.bolusai.externalsync.Delivery
import org.bolusai.externalsync.DeliveryKind
import org.bolusai.externalsync.DeliveryState
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.externalsync.WriteSwitch
import org.bolusai.meallog.MealEvent
import org.bolusai.meallog.MealLogRead
import org.bolusai.meallog.MealLogState
import org.bolusai.next.externalsync.ExternalSettingsCodes
import org.bolusai.next.externalsync.ExternalSettingsRead
import org.bolusai.next.externalsync.ExternalSyncSnapshot
import org.bolusai.next.externalsync.GlucosePassRecord
import org.bolusai.next.externalsync.NightscoutCredentials
import org.bolusai.next.externalsync.SecretChange
import org.bolusai.next.externalsync.VolatileExternalSettingsStore
import org.bolusai.status.StatusLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** ADR 0092: texts, entry lines, «Estado» items and the rules of the settings form. Synthetic data only. */
class ExternalSyncTextTest {
    private val zone = ZoneOffset.UTC
    private val t0 = 1_782_388_800_000L // 2026-06-25T12:00:00Z
    private val on = ExternalSyncSettings(dexcom = WriteSwitch(true, t0), dexcomRapid = WriteSwitch(true, t0),
        dexcomBasal = WriteSwitch(true, t0), dexcomCarbs = WriteSwitch(true, t0),
        nightscoutTreatments = WriteSwitch(true, t0), nightscoutGlucose = WriteSwitch(true, t0), nightscoutConfigured = true)
    private val empty = ExternalSyncSnapshot(emptyMap(), emptySet(), null)

    private fun delivery(kind: DeliveryKind, id: String, state: DeliveryState, code: String? = null) =
        Delivery(Delivery.key(kind, id), kind, id, t0, state, code = code, createdAtEpochMs = t0, updatedAtEpochMs = t0 + 60_000)

    @Test
    fun `with every switch off an entry shows nothing`() {
        val lines = ExternalSyncText.entry("d1", ExternalSyncTargets.dose("d1"), ExternalSyncSettings(), empty, true, zone, emptyMap())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `an entry not sent offers to send it by hand to each destination switched on`() {
        val lines = ExternalSyncText.entry("d1", ExternalSyncTargets.dose("d1"), on, empty, true, zone, emptyMap())
        assertEquals(listOf("Dexcom: sin enviar", "Nightscout: sin enviar"), lines.map { it.text })
        assertEquals(listOf("Enviar a Dexcom", "Enviar a Nightscout"), lines.map { it.button })
        assertEquals(EntryAction.Send(DeliveryKind.DEXCOM_RAPID, "d1"), lines[0].action)
    }

    @Test
    fun `a voided entry is never offered to send`() {
        val lines = ExternalSyncText.entry("d1", ExternalSyncTargets.dose("d1"), on, empty, false, zone, emptyMap())
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `a sent delivery says when and offers nothing`() {
        val sent = delivery(DeliveryKind.DEXCOM_RAPID, "d1", DeliveryState.SENT)
        val lines = ExternalSyncText.entry("d1", ExternalSyncTargets.dose("d1"), on,
            empty.copy(deliveries = mapOf(sent.key to sent)), true, zone, emptyMap())
        assertEquals("Dexcom: anotado a las 12:01", lines[0].text)
        assertNull(lines[0].button)
    }

    @Test
    fun `a waiting delivery says its cause and offers a retry with the same key`() {
        val waiting = delivery(DeliveryKind.DEXCOM_CARBS, "m1", DeliveryState.WAITING, ExternalSyncCodes.DEXCOM_NO_GLUCOSE)
        val lines = ExternalSyncText.entry("m1", ExternalSyncTargets.meal("m1", null), on,
            empty.copy(deliveries = mapOf(waiting.key to waiting)), true, zone, emptyMap())
        assertTrue(lines[0].text, lines[0].text.contains("15 minutos"))
        assertEquals(EntryAction.Retry(waiting.key), lines[0].action)
    }

    @Test
    fun `a tap result is shown on its line`() {
        val lines = ExternalSyncText.entry("d1", ExternalSyncTargets.dose("d1"), on, empty, true, zone,
            mapOf("d1:rapid" to ExternalSyncText.refused(ExternalSyncCodes.DEXCOM_WINDOW_PASSED)))
        assertTrue(lines[0].text.endsWith("no se envió: han pasado más de 48 horas desde la anotación"))
    }

    @Test
    fun `a meal goes to Dexcom only with hydrates and to Nightscout also as its dose`() {
        val meals = MealLogRead.Available(MealLogState(t0 - 86_400_000L, listOf(
            MealEvent.Meal("m0", t0, "w", "0", null, null, null, null, null, occurredAtEpochMs = t0),
            MealEvent.Meal("m1", t0, "w", "40", null, null, null, null, "d1", occurredAtEpochMs = t0)), emptyList(), emptyList()))
        assertEquals(listOf(DeliveryKind.NIGHTSCOUT_TREATMENT), ExternalSyncTargets.meal("m0", meals).map { it.first })
        val withDose = ExternalSyncTargets.meal("m1", meals)
        assertEquals(listOf(DeliveryKind.DEXCOM_CARBS, DeliveryKind.NIGHTSCOUT_TREATMENT), withDose.map { it.first })
        assertEquals(listOf("nightscout:m1:treatment", "nightscout:d1:treatment"), withDose[1].second)
    }

    @Test
    fun `basal goes only to Dexcom`() {
        assertEquals(listOf(DeliveryKind.DEXCOM_BASAL), ExternalSyncTargets.basal("b1").map { it.first })
    }

    @Test
    fun `Estado says off for every switch by default`() {
        val items = ExternalSyncText.status(ExternalSyncSettings(), empty, null, zone)
        assertEquals(3, items.size)
        assertTrue(items.all { it.level == StatusLevel.OFF })
    }

    @Test
    fun `Estado says how many readings wait and since when`() {
        val item = ExternalSyncText.glucose(on, empty.copy(glucose = GlucosePassRecord(t0, ExternalSyncCodes.NS_TIMEOUT, 3, t0 - 600_000)),
            null, zone)
        assertEquals(StatusLevel.WARNING, item.level)
        assertTrue(item.summary, item.summary.contains("3 lecturas pendientes desde el 25/06/2026 11:50"))
        assertEquals(ExternalSyncCodes.NS_TIMEOUT, item.code)
    }

    @Test
    fun `no text names another app and every code has words`() {
        val texts = listOf(ExternalSyncText.NS_ABOUT, ExternalSyncText.DEXCOM_ABOUT, ExternalSyncText.RECEIVER_MISSING,
            ExternalSyncText.ADDRESS_HELP, ExternalSyncText.SECRET_SAVED) +
            ExternalSyncCodesList.all.map { ExternalSyncText.cause(it, null) }
        texts.forEach { text ->
            listOf("bolus_ai", "Legacy", "Hermes", "Techne").forEach { name -> assertFalse(text, text.contains(name, ignoreCase = true)) }
        }
        ExternalSyncCodesList.all.forEach { assertFalse(it, ExternalSyncText.cause(it, null).startsWith("código")) }
    }

    @Test
    fun `switches are off by default and turning one on stores the instant`() {
        val store = VolatileExternalSettingsStore()
        val before = (store.read() as ExternalSettingsRead.Loaded).stored.settings
        assertEquals(ExternalSyncSettings.DEFAULT, before)
        assertNull(store.saveDexcom(true, true, false, false, t0))
        val after = (store.read() as ExternalSettingsRead.Loaded).stored.settings
        assertEquals(WriteSwitch(true, t0), after.dexcomRapid)
        assertEquals(t0, after.activation(DeliveryKind.DEXCOM_RAPID))
        assertNull(after.activation(DeliveryKind.DEXCOM_BASAL))
        // Saving again later keeps the first instant; turning it off and on starts a new one.
        store.saveDexcom(true, true, false, false, t0 + 1_000)
        assertEquals(t0, (store.read() as ExternalSettingsRead.Loaded).stored.settings.dexcomRapid.sinceEpochMs)
        store.saveDexcom(true, false, false, false, t0 + 2_000)
        store.saveDexcom(true, true, false, false, t0 + 3_000)
        assertEquals(t0 + 3_000, (store.read() as ExternalSettingsRead.Loaded).stored.settings.dexcomRapid.sinceEpochMs)
    }

    @Test
    fun `a Nightscout switch needs an address and a secret, and the secret is never read back as text`() {
        val store = VolatileExternalSettingsStore()
        assertEquals(ExternalSettingsCodes.NEEDS_ADDRESS_AND_SECRET,
            store.saveNightscout("https://ns.example.test", SecretChange.Keep, true, false, t0))
        assertEquals(ExternalSettingsCodes.ADDRESS_INVALID,
            store.saveNightscout("https://user@ns.example.test/?x=1", SecretChange.Replace("synthetic"), true, false, t0))
        assertNull(store.saveNightscout("https://ns.example.test", SecretChange.Replace("synthetic"), true, false, t0))
        val stored = (store.read() as ExternalSettingsRead.Loaded).stored
        assertTrue(stored.secretSaved)
        assertTrue(stored.settings.nightscoutConfigured)
        assertFalse(stored.toString().contains("synthetic"))
        assertTrue(store.credentials() is NightscoutCredentials.Present)
        assertNull(store.saveNightscout("https://ns.example.test", SecretChange.Remove, false, false, t0))
        assertEquals(NightscoutCredentials.Absent, store.credentials())
    }
}

/** Every stable code of the planner and the platform, so each one is checked to have its own words. */
private object ExternalSyncCodesList {
    val all = listOf(ExternalSyncCodes.SWITCH_OFF, ExternalSyncCodes.ENTRY_VOIDED, ExternalSyncCodes.ENTRY_REPLACED,
        ExternalSyncCodes.ENTRY_NOT_FOUND, ExternalSyncCodes.BEFORE_ACTIVATION, ExternalSyncCodes.NOT_RETRYABLE,
        ExternalSyncCodes.UNITS_UNKNOWN, ExternalSyncCodes.CARBS_UNKNOWN, ExternalSyncCodes.CARBS_NOT_POSITIVE,
        ExternalSyncCodes.DEXCOM_NO_GLUCOSE, ExternalSyncCodes.DEXCOM_GLUCOSE_UNREADABLE, ExternalSyncCodes.DEXCOM_WINDOW_PASSED,
        ExternalSyncCodes.DEXCOM_RECEIVER_UNAVAILABLE, ExternalSyncCodes.DEXCOM_BROADCAST_FAILED,
        ExternalSyncCodes.DEXCOM_OUTCOME_UNKNOWN, ExternalSyncCodes.DEXCOM_ORIGINAL_SENT, ExternalSyncCodes.NS_NOT_CONFIGURED,
        ExternalSyncCodes.NS_URL_INVALID, ExternalSyncCodes.NS_UNAUTHORIZED, ExternalSyncCodes.NS_HTTP_STATUS,
        ExternalSyncCodes.NS_SERVER_ERROR, ExternalSyncCodes.NS_TIMEOUT, ExternalSyncCodes.NS_UNREACHABLE,
        ExternalSyncCodes.NS_RESPONSE_LOST, ExternalSyncCodes.NS_NO_REMOTE_ID, ExternalSyncCodes.NS_BAD_ANSWER,
        ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION, ExternalSyncCodes.NS_REFUSED, ExternalSyncCodes.ALREADY_REQUESTED,
        ExternalSyncCodes.STORE_READ_FAILED, ExternalSyncCodes.STORE_WRITE_FAILED, ExternalSyncCodes.STORE_UNSUPPORTED_SCHEMA)
}
