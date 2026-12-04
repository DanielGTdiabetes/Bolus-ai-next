package org.bolusai.engine.alerts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CandidateGlucoseAlertsTest {
    private val balanced = AlertPreferences(true, AlertMode.BALANCED, 23 * 60, 7 * 60, 20, 120)
    private val t0 = 1_791_799_200_000L
    private val noon = 12 * 3600

    private fun ids(): () -> String {
        var next = 0
        return { "e${++next}" }
    }

    private fun readings(now: Long, vararg values: Int, endMinutes: Int = 0): AlertGlucose.Readings =
        AlertGlucose.Readings(values.mapIndexed { i, v ->
            AlertReading(now - ((values.size - 1 - i) * 5L + endMinutes) * 60_000L, v)
        })

    private fun input(now: Long, glucose: AlertGlucose, iob: AlertIob = AlertIob.Known(0.0),
                      meals: AlertMeals = AlertMeals.Known(emptyList())) = AlertInput(now, glucose, iob, meals)

    @Test
    fun reproducesEveryLegacyVector() {
        assertEquals(CandidateGlucoseAlertRules.LEGACY_SHA, LEGACY_ALERT_VECTORS_SHA)
        assertEquals(32, LEGACY_ALERT_VECTORS.size)
        for (vector in LEGACY_ALERT_VECTORS) replay(vector)
    }

    private fun replay(vector: LegacyAlertVector) {
        val p = vector.preferences
        var preferences = AlertPreferences(p.enabled, AlertMode.entries.single { it.code == p.mode }, p.quietStartMinute,
            p.quietEndMinute, p.repeatCriticalMinutes, p.repeatHighMinutes)
        var episodes = emptyList<AlertEpisode>()
        val newId = ids()
        vector.steps.forEachIndexed { index, step ->
            val where = "${vector.name} step $index"
            when (step) {
                LegacyAlertDisable -> preferences = preferences.copy(enabled = false)
                is LegacyAlertAct -> {
                    episodes = CandidateGlucoseAlerts.act(episodes, step.episodeId,
                        AlertAction.entries.single { it.code == step.action }, step.atMs)
                    assertRows(step.episodes, episodes, where)
                }
                is LegacyAlertCycle -> {
                    val glucose = step.readings?.let { list ->
                        AlertGlucose.Readings(list.map { AlertReading(step.atMs - it.secondsBefore * 1000, it.mgDl) })
                    } ?: AlertGlucose.Unavailable("glucose.source_unavailable")
                    val meals = AlertMeals.Known(step.meals.map {
                        AlertMeal(it.id, step.atMs - it.secondsBefore * 1000, it.grams.toDouble())
                    })
                    val cycle = CandidateGlucoseAlerts.cycle(episodes, preferences,
                        AlertInput(step.atMs, glucose, AlertIob.Known(step.iob.toDouble()), meals), step.localSecondOfDay, newId)
                    episodes = cycle.episodes
                    if (preferences.enabled) {
                        assertEquals(step.state, cycle.snapshot.state.code, "$where state")
                        assertEquals(step.current, cycle.snapshot.currentMgDl, "$where current")
                        assertEquals(step.predicted, cycle.snapshot.predicted20MinMgDl, "$where predicted")
                    }
                    assertEquals(step.notified, cycle.notify?.id, "$where notified")
                    assertRows(step.episodes, episodes, where)
                    assertFalse(cycle.usableForTreatment)
                }
            }
        }
    }

    private fun assertRows(expected: List<LegacyAlertRow>, actual: List<AlertEpisode>, where: String) {
        assertEquals(expected.map { it.id }, actual.map { it.id }.sortedBy { it.drop(1).toInt() }, "$where ids")
        for (row in expected) {
            val e = actual.single { it.id == row.id }
            val label = "$where ${row.id}"
            assertEquals(row.fingerprint, e.fingerprint, "$label fingerprint")
            assertEquals(row.kind, e.kind.code, "$label kind")
            assertEquals(row.severity, e.severity.code, "$label severity")
            assertEquals(row.status, e.status.code, "$label status")
            assertEquals(row.variant, e.variant.code, "$label variant")
            assertEquals(row.route, e.route.code, "$label route")
            assertEquals(row.detail, e.detail, "$label detail")
            assertEquals(row.openedAt, e.openedAtEpochMs, "$label opened")
            assertEquals(row.updatedAt, e.updatedAtEpochMs, "$label updated")
            assertEquals(row.lastNotifiedAt, e.lastNotifiedAtEpochMs, "$label notified")
            assertEquals(row.acknowledgedAt, e.acknowledgedAtEpochMs, "$label acknowledged")
            assertEquals(row.snoozedUntil, e.snoozedUntilEpochMs, "$label snoozed")
            assertEquals(row.resolvedAt, e.resolvedAtEpochMs, "$label resolved")
            assertEquals(row.expiresAt, e.expiresAtEpochMs, "$label expires")
        }
    }

    @Test
    fun unknownActiveInsulinNeverGivesLegacyAdvice() {
        val cycle = CandidateGlucoseAlerts.cycle(emptyList(), balanced,
            input(t0, readings(t0, 185, 190, 195, 200), iob = AlertIob.Unknown("iob.history.insufficient_window")), noon, ids())
        val high = cycle.episodes.single()
        assertEquals(AlertVariant.HIGH_ACTIVE_INSULIN_UNKNOWN, high.variant)
        assertEquals(AlertRoute.FORECAST, high.route)
        assertEquals(high, cycle.notify?.copy(status = high.status))
    }

    @Test
    fun unreadableMealsSkipOnlyTheAfterMealReview() {
        val cycle = CandidateGlucoseAlerts.cycle(emptyList(), balanced,
            input(t0, readings(t0, 190, 190, 190, 190), iob = AlertIob.Known(1.0),
                meals = AlertMeals.Unknown("meal_log.unreadable")), noon, ids())
        assertEquals(listOf(AlertKind.SUSTAINED_HIGH), cycle.episodes.map { it.kind })
    }

    @Test
    fun sourceUnavailableKeepsItsCause() {
        val cycle = CandidateGlucoseAlerts.cycle(emptyList(), balanced,
            input(t0, AlertGlucose.Unavailable("glucose.receiver_disabled")), noon, ids())
        val row = cycle.episodes.single()
        assertEquals("data_quality:source_unavailable", row.fingerprint)
        assertEquals("glucose.receiver_disabled", row.detail)
        assertEquals(AlertState.UNAVAILABLE, cycle.snapshot.state)
        assertNull(cycle.notify, "info is not sent when balanced")
    }

    @Test
    fun actingOnAnEpisodeNoLongerActiveChangesNothing() {
        val newId = ids()
        val first = CandidateGlucoseAlerts.cycle(emptyList(), balanced, input(t0, readings(t0, 74)), noon, newId)
        val resolved = CandidateGlucoseAlerts.cycle(first.episodes, balanced,
            input(t0 + 300_000, readings(t0 + 300_000, 120, 121)), noon, newId).episodes
        assertEquals(AlertStatus.RESOLVED, resolved.single { it.id == "e1" }.status)
        assertEquals(AlertKind.HYPO_RECOVERY, resolved.single { it.id == "e2" }.kind)
        assertEquals(resolved, CandidateGlucoseAlerts.act(resolved, "e1", AlertAction.ACKNOWLEDGE, t0 + 400_000))
        assertFailsWith<IllegalArgumentException> {
            CandidateGlucoseAlerts.act(resolved, "e9", AlertAction.DISMISS, t0 + 400_000)
        }
    }

    @Test
    fun activeListAppliesExpiryAndSnoozeEnd() {
        val first = CandidateGlucoseAlerts.cycle(emptyList(), balanced, input(t0, readings(t0, 74)), noon, ids())
        val snoozed = CandidateGlucoseAlerts.act(first.episodes, "e1", AlertAction.SNOOZE, t0)
        assertEquals(AlertStatus.SNOOZED, CandidateGlucoseAlerts.active(snoozed, t0 + 29 * 60_000L).single().status)
        assertEquals(AlertStatus.OPEN, CandidateGlucoseAlerts.active(snoozed, t0 + 30 * 60_000L).single().status)
    }

    @Test
    fun preferencesHaveNoDefaultAndRefuseEqualQuietHours() {
        assertFailsWith<IllegalArgumentException> { balanced.copy(quietEndMinute = 23 * 60) }
        assertFailsWith<IllegalArgumentException> { balanced.copy(repeatHighMinutes = 0) }
        assertFailsWith<IllegalArgumentException> { balanced.copy(quietStartMinute = 1440) }
        assertTrue(CandidateGlucoseAlerts.insideQuietHours(balanced, 23 * 3600))
        assertTrue(CandidateGlucoseAlerts.insideQuietHours(balanced, 6 * 3600 + 3599))
        assertFalse(CandidateGlucoseAlerts.insideQuietHours(balanced, 7 * 3600))
    }

    @Test
    fun refusesDuplicatedFingerprintsAndTimeOutsideTheDay() {
        val one = CandidateGlucoseAlerts.cycle(emptyList(), balanced, input(t0, readings(t0, 74)), noon, ids()).episodes
        assertFailsWith<IllegalArgumentException> {
            CandidateGlucoseAlerts.cycle(one + one.single().copy(id = "e2"), balanced, input(t0, readings(t0, 74)), noon, ids())
        }
        assertFailsWith<IllegalArgumentException> {
            CandidateGlucoseAlerts.cycle(emptyList(), balanced, input(t0, readings(t0, 74)), 86_400, ids())
        }
    }
}
