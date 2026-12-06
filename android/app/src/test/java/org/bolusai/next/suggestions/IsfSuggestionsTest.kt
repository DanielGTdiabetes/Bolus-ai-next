package org.bolusai.next.suggestions

import org.bolusai.engine.EngineIdentity
import org.bolusai.engine.isfcheck.IsfBucketStat
import org.bolusai.engine.isfcheck.IsfBucketStatus
import org.bolusai.engine.isfcheck.IsfCheckOutcome
import org.bolusai.engine.isfcheck.IsfCheckResult
import org.bolusai.engine.isfcheck.IsfCheckRules
import org.bolusai.engine.isfcheck.IsfSuggestionRules
import org.bolusai.next.ui.IsfCheckText
import org.bolusai.next.ui.IsfSuggestionState
import org.bolusai.next.ui.IsfSuggestionText
import org.bolusai.next.ui.IsfSuggestionsView
import org.bolusai.profile.CanonicalDecimal
import org.bolusai.profile.ClinicalProfileRepository
import org.bolusai.profile.ClinicalProfiles
import org.bolusai.profile.ConfirmationDecision
import org.bolusai.profile.ConfirmationEvent
import org.bolusai.profile.ConfirmationPolicy
import org.bolusai.profile.ConfirmationRequest
import org.bolusai.profile.ConfirmationWrite
import org.bolusai.profile.GlucoseUnit
import org.bolusai.profile.InsulinCurveCode
import org.bolusai.profile.OperationId
import org.bolusai.profile.OperationIds
import org.bolusai.profile.ParameterSchedule
import org.bolusai.profile.ProfileCatalog
import org.bolusai.profile.ProfileClock
import org.bolusai.profile.ProfileContent
import org.bolusai.profile.ProfileFailure
import org.bolusai.profile.ProfileGateState
import org.bolusai.profile.ProfileLimit
import org.bolusai.profile.ProfileOrigin
import org.bolusai.profile.ProfileParameter
import org.bolusai.profile.ProfileRead
import org.bolusai.profile.ProfileRecord
import org.bolusai.profile.ProfileRecordRead
import org.bolusai.profile.ProfileRetention
import org.bolusai.profile.ProfileSave
import org.bolusai.profile.ProfileTimeZone
import org.bolusai.profile.ProfileValue
import org.bolusai.profile.ProfileVersion
import org.bolusai.profile.ProfileWrite
import org.bolusai.profile.ProfileWriteDecision
import org.bolusai.profile.ProfileWritePolicy
import org.bolusai.profile.RetentionMark
import org.bolusai.profile.Setting
import org.bolusai.profile.TimeSegment
import org.bolusai.profile.TimeZoneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** Mirrors the SQLite adapter with the shared policies, pruning after every save as ADR 0034 does. Synthetic only. */
private class MemoryProfiles : ClinicalProfileRepository {
    val versions = mutableListOf<ProfileVersion>()
    val events = mutableListOf<ConfirmationEvent>()
    var mark = RetentionMark.NOTHING_PRUNED
    var unreadable = false

    private fun record(): ProfileRecordRead =
        if (unreadable) ProfileRecordRead.Failed(ProfileFailure.READ_FAILED) else ProfileRecord.validate(versions.toList(), events.toList(), mark)

    override fun readVersions(): ProfileRead = ProfileRead.Loaded(versions.toList())
    override fun readRecord(): ProfileRecordRead = record()

    override fun save(write: ProfileWrite, createdAtEpochMs: Long, writer: String): ProfileSave {
        (record() as? ProfileRecordRead.Failed)?.let { return ProfileSave.Failed(it.reason) }
        val latest = versions.maxByOrNull { it.version }
        return when (val decision = ProfileWritePolicy.evaluate(write, createdAtEpochMs, writer, latest,
            versions.firstOrNull { it.version == write.baseVersion + 1 }, null)) {
            is ProfileWriteDecision.Insert -> {
                versions.add(decision.version)
                val retention = ProfileRetention.plan((record() as ProfileRecordRead.Loaded).record)
                events.removeAll { it.seq in retention.droppedEvents }
                versions.removeAll { it.version in retention.droppedVersions }
                mark = retention.mark
                ProfileSave.Saved(decision.version)
            }
            is ProfileWriteDecision.Existing -> ProfileSave.Saved(decision.version)
            is ProfileWriteDecision.Reject -> ProfileSave.Failed(decision.reason)
        }
    }

    override fun appendConfirmation(request: ConfirmationRequest, recordedAtEpochMs: Long, writer: String,
                                    zones: TimeZoneRules): ConfirmationWrite {
        val record = when (val read = record()) {
            is ProfileRecordRead.Failed -> return ConfirmationWrite.Failed(read.reason)
            is ProfileRecordRead.Loaded -> read.record
        }
        return when (val decision = ConfirmationPolicy.evaluate(request, recordedAtEpochMs, writer, record, zones)) {
            is ConfirmationDecision.Reject -> ConfirmationWrite.Failed(decision.reason)
            is ConfirmationDecision.Replay -> ConfirmationWrite.Recorded(decision.event, true, record)
            is ConfirmationDecision.Insert -> {
                events.add(decision.event)
                ConfirmationWrite.Recorded(decision.event, false, (record() as ProfileRecordRead.Loaded).record)
            }
        }
    }
}

/** ADR 0073: the store, the use cases and the texts of «Sugerencias de ISF». Synthetic values only. */
class IsfSuggestionsTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private var now = 1_796_400_000_000L
    private var nextId = 0
    private val store = InMemoryIsfSuggestionStore()
    private val actions = IsfSuggestionActions(store, { "s${++nextId}" }, { now })
    private val repository = MemoryProfiles()
    private val profiles = ClinicalProfiles(repository, ProfileClock { now }, "test/synthetic", TimeZoneRules { true })
    private var operation = 0
    private val operations = OperationIds { OperationId("00000000-0000-4000-8000-" + (++operation).toString().padStart(12, '0')) }

    private fun entered(text: String) = ProfileValue.Entered(CanonicalDecimal(text))

    private fun content(sensitivity: List<TimeSegment>, unit: GlucoseUnit = GlucoseUnit.MG_DL): ProfileContent =
        ProfileContent(ProfileCatalog.CURRENT_SCHEMA, Setting.Declared(unit), Setting.Declared(ProfileTimeZone("Europe/Madrid")),
            listOf(ParameterSchedule.allDay(ProfileParameter.CARB_RATIO, entered("10")),
                ParameterSchedule(ProfileParameter.INSULIN_SENSITIVITY, sensitivity),
                ParameterSchedule.allDay(ProfileParameter.GLUCOSE_TARGET, entered(if (unit == GlucoseUnit.MG_DL) "110" else "6.1"))))
            .withLimit(ProfileLimit.ROUND_STEP, entered("0.1"))
            .withLimit(ProfileLimit.MAX_BOLUS, entered("15"))
            .withLimit(ProfileLimit.MAX_CORRECTION, entered("5"))
            .withLimit(ProfileLimit.MAX_IOB, entered("0"))
            .withLimit(ProfileLimit.MIN_BOLUS_INTERVAL, entered("0"))
            .withLimit(ProfileLimit.INSULIN_DIA, entered("4"))
            .withInsulinCurve(Setting.Declared(InsulinCurveCode.LINEAR))

    /** Saves [sensitivity] as the settings and puts them in use, as «Guardar» does. */
    private fun seed(sensitivity: List<TimeSegment>, unit: GlucoseUnit = GlucoseUnit.MG_DL) {
        val base = repository.versions.maxOfOrNull { it.version } ?: 0
        val saved = repository.save(ProfileWrite(base, content(sensitivity, unit), ProfileOrigin.MANUAL, null), now, "test/synthetic")
        assertTrue(saved.toString(), saved is ProfileSave.Saved)
        val state = profiles.readState() as ProfileGateState.Evaluated
        if (state.canConfirm) profiles.record(profiles.confirmRequest(state, operations.next()))
    }

    private fun sensitivity(): List<TimeSegment> =
        ((profiles.readState() as ProfileGateState.Evaluated).latest.content.schedule(ProfileParameter.INSULIN_SENSITIVITY)).segments

    private fun suggestion(id: String, from: Int, to: Int, old: Double = 50.0, new: Double = 55.0,
                           source: IsfSuggestionSource = IsfSuggestionSource.ISF_CHECK) = IsfSuggestion(id, now,
        "morn_${from}_$to", from, to, if (new > old) IsfSuggestionDirection.INCREASE else IsfSuggestionDirection.DECREASE,
        "Análisis ISF (Mañana (06-12)): Detectado cambio significativo.",
        IsfSuggestionEvidence(source, old, new, 0.35, "high", 70.0, 14), IsfSuggestionRules.ID)

    private fun stat(key: String, from: Int, to: Int, status: IsfBucketStatus, confidence: String, current: Double,
                     suggested: Double?) = IsfBucketStat(key, from, to, 12, current, 70.0, 62.0 to 75.0, 0.4, status,
        when (status) {
            IsfBucketStatus.STRONG_DROP -> org.bolusai.engine.isfcheck.IsfSuggestion.INCREASE
            IsfBucketStatus.WEAK_DROP -> org.bolusai.engine.isfcheck.IsfSuggestion.DECREASE
            else -> null
        }, suggested, confidence)

    private fun result(vararg buckets: IsfBucketStat) = IsfCheckResult(EngineIdentity.VERSION, IsfCheckRules.ID,
        IsfCheckRules.LEGACY_SHA, now, 14, IsfCheckOutcome.Computed(buckets.toList(), emptyList(), false, 0, emptyMap(),
            "increase", 40.0))

    private fun pending() = (store.read() as IsfSuggestionRead.Available).pending

    @Test fun theStoreKeepsEachIdOnceOnePendingPerStretchAndDecidesOnce() {
        val first = suggestion("a", 360, 720)
        assertEquals(IsfSuggestionInsert.Inserted(first), store.insert(first))
        assertEquals(IsfSuggestionInsert.AlreadyStored(first), store.insert(first))
        assertEquals(IsfSuggestionInsert.Failed(IsfSuggestionCodes.ID_CONFLICT), store.insert(first.copy(reason = "otra")))
        // Any overlapping stretch is blocked, whatever its source; one that only touches it is not.
        val overlapping = suggestion("b", 600, 900, source = IsfSuggestionSource.AUTOSENS_ADVISOR)
        assertEquals(IsfSuggestionInsert.PendingExists(first), store.insert(overlapping))
        val touching = suggestion("c", 720, 1080)
        assertEquals(IsfSuggestionInsert.Inserted(touching), store.insert(touching))
        assertEquals(listOf("c", "a").toSet(), pending().map { it.id }.toSet())

        val rejected = store.resolve("a", IsfSuggestionStatus.REJECTED, now + 1, null, null) as IsfSuggestionResolve.Resolved
        assertEquals(now + 1, rejected.suggestion.resolvedAtEpochMs)
        assertEquals(IsfSuggestionResolve.NotPending(rejected.suggestion),
            store.resolve("a", IsfSuggestionStatus.ACCEPTED, now + 2, 55.0, 3))
        assertEquals(IsfSuggestionResolve.NotFound, store.resolve("x", IsfSuggestionStatus.REJECTED, now, null, null))
        // Accepting needs the value written and the version; a value that is not the suggested one is refused.
        assertEquals(IsfSuggestionResolve.Failed(IsfSuggestionCodes.INVALID),
            store.resolve("c", IsfSuggestionStatus.ACCEPTED, now, null, null))
        assertEquals(IsfSuggestionResolve.Failed(IsfSuggestionCodes.INVALID),
            store.resolve("c", IsfSuggestionStatus.ACCEPTED, now, 56.0, 4))
        // Once decided, the stretch takes a new suggestion again.
        val again = suggestion("b", 360, 600, source = IsfSuggestionSource.AUTOSENS_ADVISOR)
        assertTrue(store.insert(again) is IsfSuggestionInsert.Inserted)
        // Newest first; on equal instants the one stored later first.
        assertEquals(listOf("b", "c", "a"), (store.read() as IsfSuggestionRead.Available).suggestions.map { it.id })
    }

    @Test fun anUnreadableStoreIsACauseNeverAnEmptyList() {
        store.failure = IsfSuggestionCodes.READ_FAILED
        assertEquals(IsfSuggestionRead.Failed(IsfSuggestionCodes.READ_FAILED), store.read())
        val view = IsfSuggestionText.view(store.read(), madrid, IsfSuggestionState())
        assertEquals(IsfSuggestionsView.Unavailable("No se pueden leer las sugerencias de ISF (isf_suggestions.read_failed)."), view)
        assertEquals(IsfSuggestionGeneration(emptyList(), 0, IsfSuggestionCodes.READ_FAILED),
            actions.generate(result(stat("morn", 360, 720, IsfBucketStatus.STRONG_DROP, "high", 50.0, 55.0))))
        assertEquals(IsfSuggestionsView.Unavailable("No se pueden leer las sugerencias de ISF: el archivo es de otra versión."),
            IsfSuggestionText.view(IsfSuggestionRead.Failed(IsfSuggestionCodes.UNSUPPORTED_SCHEMA), madrid, IsfSuggestionState()))
    }

    @Test fun aCheckResultStoresItsSuggestionsOnceAndTheirTextsFollowLegacy() {
        val check = result(stat("madrugada", 0, 360, IsfBucketStatus.OK, "high", 40.0, null),
            stat("morn_360_570", 360, 570, IsfBucketStatus.STRONG_DROP, "high", 50.0, 55.0),
            stat("morn_570_720", 570, 720, IsfBucketStatus.WEAK_DROP, "medium", 45.0, 40.5),
            stat("afternoon", 720, 1080, IsfBucketStatus.WEAK_DROP, "high", 50.0, 45.0),
            stat("night", 1080, 1440, IsfBucketStatus.STRONG_DROP, "high", 18.0, 18.9))
        val generation = actions.generate(check)
        assertEquals(listOf("morn_360_570", "afternoon"), generation.created.map { it.bucketKey })
        assertEquals(1, generation.skipped)
        val morning = generation.created.first()
        assertEquals(IsfSuggestionEvidence(IsfSuggestionSource.ISF_CHECK, 50.0, 55.0, 0.4, "high", 70.0, 14), morning.evidence)
        assertEquals(IsfSuggestionDirection.INCREASE, morning.direction)
        assertEquals("Análisis ISF (Mañana (06:00-09:30)): Detectado cambio significativo. La insulina está cayendo MÁS " +
            "de lo esperado (Sensible). Se sugiere subir factor.", morning.reason)
        assertEquals(IsfSuggestionRules.ID, morning.ruleSetId)
        // The same result again finds them pending and stores nothing.
        assertEquals(IsfSuggestionGeneration(emptyList(), 3), actions.generate(check))

        val view = IsfSuggestionText.view(store.read(), madrid, IsfSuggestionState()) as IsfSuggestionsView.Listed
        val card = view.pending.single { it.id == morning.id }
        assertEquals("Mañana (06:00–09:30)", card.title)
        assertEquals("Aceptar (55)", card.acceptLabel)
        assertEquals(listOf(morning.reason, "Actual: 50 → Sugerido: 55",
            "Confianza: alta · ISF observado (mediana): 70 · 14 días analizados", "Creada el 04/12/2026 17:00"), card.lines)
        assertEquals("Resueltas (0)", view.resolvedTitle)
        val notice = IsfSuggestionText.notice(morning)
        assertEquals("Sugerencia ISF: Mañana (06:00–09:30)", notice.title)
        assertEquals("${morning.reason}\nActual: 50 → Sugerido: 55\nConfianza: alta", notice.body)
        assertEquals("Aceptar (55)", notice.accept)

        // «Comprobar ISF» points a stretch with a pending suggestion to its button; the others keep the old sentence.
        val offered = IsfCheckText.bucket(check.outcome.let { (it as IsfCheckOutcome.Computed).buckets[1] }, suggested = true)
        assertTrue(offered.lines.contains("Valor sugerido: 55. Puedes aceptarlo en «Sugerencias de ISF»."))
        val plain = IsfCheckText.bucket((check.outcome as IsfCheckOutcome.Computed).buckets[2])
        assertTrue(plain.lines.contains("Valor orientativo: 40,5. Solo cambia si lo escribes en Ajustes → Cálculo."))
    }

    @Test fun theAdvisorAddsThroughTheSameStoreAndRulesWithItsOwnTexts() {
        val added = actions.add(IsfSuggestionSource.AUTOSENS_ADVISOR, 360, 720, 50.0, 54.3, "Autosens: x (Ratio 0.92)",
            "autosens-candidate", autosensRatio = 0.92, id = "adv-1") as IsfSuggestionInsert.Inserted
        assertEquals("autosens_advisor_360_720", added.suggestion.bucketKey)
        assertEquals(IsfSuggestionDirection.INCREASE, added.suggestion.direction)
        assertEquals(IsfSuggestionEvidence(IsfSuggestionSource.AUTOSENS_ADVISOR, 50.0, 54.3, autosensRatio = 0.92),
            added.suggestion.evidence)
        // Idempotent by id; and the check does not add another one over the same minutes.
        assertTrue(actions.add(IsfSuggestionSource.AUTOSENS_ADVISOR, 360, 720, 50.0, 54.3, "Autosens: x (Ratio 0.92)",
            "autosens-candidate", autosensRatio = 0.92, id = "adv-1") is IsfSuggestionInsert.AlreadyStored)
        assertEquals(IsfSuggestionGeneration(emptyList(), 1),
            actions.generate(result(stat("morn", 360, 720, IsfBucketStatus.STRONG_DROP, "high", 50.0, 55.0))))
        assertEquals(IsfSuggestionInsert.Failed(IsfSuggestionCodes.INVALID), actions.add(IsfSuggestionSource.AUTOSENS_ADVISOR,
            720, 360, 50.0, 54.0, "x", "r"))
        val notice = IsfSuggestionText.notice(added.suggestion)
        assertEquals("Autosens detectado", notice.title)
        assertEquals("He detectado un cambio de sensibilidad (-7 %).\nFranja: Franja (06:00–12:00)\n" +
            "Actual: 50 → Sugerido: 54,3\n¿Quieres actualizar tus ajustes?", notice.body)
        assertEquals("Autosens · ratio calculado: 92 %", IsfSuggestionText.evidence(added.suggestion))
    }

    @Test fun acceptingAWholeSegmentWritesANewVersionInUseAndMarksIt() {
        seed(listOf(TimeSegment(0, 360, entered("40")), TimeSegment(360, 720, entered("50")), TimeSegment(720, 1440, entered("45"))))
        val before = (profiles.readState() as ProfileGateState.Evaluated).latest
        store.insert(suggestion("a", 360, 720))
        now += 60_000
        val outcome = actions.accept("a", profiles, operations) as IsfAcceptOutcome.Accepted
        val state = profiles.readState() as ProfileGateState.Evaluated
        assertEquals(before.version + 1, state.latest.version)
        assertTrue(outcome.inUse)
        assertEquals(state.latest.version, state.activeConfirmation?.profileVersion)
        assertEquals(listOf(TimeSegment(0, 360, entered("40")), TimeSegment(360, 720, entered("55")),
            TimeSegment(720, 1440, entered("45"))), sensitivity())
        // Everything else is exactly as it was.
        assertEquals(before.content.copy(schedules = state.latest.content.schedules), state.latest.content)
        assertEquals(before.content.schedules.filter { it.parameter != ProfileParameter.INSULIN_SENSITIVITY },
            state.latest.content.schedules.filter { it.parameter != ProfileParameter.INSULIN_SENSITIVITY })
        assertEquals(IsfSuggestionStatus.ACCEPTED, outcome.suggestion.status)
        assertEquals(now, outcome.suggestion.resolvedAtEpochMs)
        assertEquals(55.0, outcome.suggestion.appliedIsf)
        assertEquals(state.latest.version, outcome.suggestion.appliedProfileVersion)
        assertEquals("Ajustes actualizados: el ISF de Mañana (06:00–12:00) ahora es 55.", IsfSuggestionText.outcome(outcome))
        // Done once: a second «Aceptar» writes nothing.
        assertEquals(IsfAcceptOutcome.AlreadyDecided(outcome.suggestion), actions.accept("a", profiles, operations))
        assertEquals(state.latest.version, (profiles.readState() as ProfileGateState.Evaluated).latest.version)
        assertEquals("Esta sugerencia ya estaba aceptada.", IsfSuggestionText.outcome(actions.accept("a", profiles, operations)))
    }

    @Test fun acceptingInsideASegmentSplitsItAndNeighboursWithTheNewValueMerge() {
        seed(listOf(TimeSegment(0, 1440, entered("50"))))
        store.insert(suggestion("a", 570, 720, new = 55.0))
        assertTrue(actions.accept("a", profiles, operations) is IsfAcceptOutcome.Accepted)
        assertEquals(listOf(TimeSegment(0, 570, entered("50")), TimeSegment(570, 720, entered("55")),
            TimeSegment(720, 1440, entered("50"))), sensitivity())

        // The stretch next to it gets the same value: the two meet at 12:00 and become one segment.
        store.insert(suggestion("b", 720, 1080, new = 55.0))
        assertTrue(actions.accept("b", profiles, operations) is IsfAcceptOutcome.Accepted)
        assertEquals(listOf(TimeSegment(0, 570, entered("50")), TimeSegment(570, 1080, entered("55")),
            TimeSegment(1080, 1440, entered("50"))), sensitivity())

        // Equal neighbours away from the stretch are the user's and stay apart.
        seed(listOf(TimeSegment(0, 180, entered("50")), TimeSegment(180, 360, entered("50")), TimeSegment(360, 1440, entered("45"))))
        store.insert(suggestion("c", 360, 720, old = 45.0, new = 50.0))
        assertTrue(actions.accept("c", profiles, operations) is IsfAcceptOutcome.Accepted)
        assertEquals(listOf(TimeSegment(0, 180, entered("50")), TimeSegment(180, 720, entered("50")),
            TimeSegment(720, 1440, entered("45"))), sensitivity())
    }

    @Test fun aChangedProfileOrAnotherUnitWritesNothingAndKeepsItPending() {
        seed(listOf(TimeSegment(0, 600, entered("50")), TimeSegment(600, 1440, entered("52.5"))))
        val version = (profiles.readState() as ProfileGateState.Evaluated).latest.version
        store.insert(suggestion("a", 360, 720))
        val refused = actions.accept("a", profiles, operations) as IsfAcceptOutcome.Refused
        assertEquals(IsfRangeEdits.VALUE_CHANGED, refused.cause)
        assertEquals(listOf("50", "52.5"), refused.current)
        assertEquals("El ISF de esa franja ya no es 50 (ahora 50, 52,5): no se ha cambiado nada.", IsfSuggestionText.outcome(refused))
        assertEquals(version, (profiles.readState() as ProfileGateState.Evaluated).latest.version)
        assertEquals(listOf("a"), pending().map { it.id })

        repository.unreadable = true
        assertEquals(IsfAcceptOutcome.Refused(pending().single(), "profile.unreadable"), actions.accept("a", profiles, operations))
        assertEquals("No se pueden leer los ajustes de cálculo.",
            IsfSuggestionText.outcome(actions.accept("a", profiles, operations)))
        assertEquals(listOf("a"), pending().map { it.id })
    }

    @Test fun settingsInMmolWriteNothingAndKeepItPending() {
        seed(listOf(TimeSegment(0, 1440, entered("2.8"))), GlucoseUnit.MMOL_L)
        val version = (profiles.readState() as ProfileGateState.Evaluated).latest.version
        store.insert(suggestion("a", 360, 720))
        val unit = actions.accept("a", profiles, operations) as IsfAcceptOutcome.Refused
        assertEquals(IsfRangeEdits.UNIT_NOT_MG_DL, unit.cause)
        assertEquals("Los ajustes están en mmol/L y la sugerencia en mg/dL: no se ha cambiado nada.", IsfSuggestionText.outcome(unit))
        assertEquals(version, (profiles.readState() as ProfileGateState.Evaluated).latest.version)
        assertEquals(listOf("a"), pending().map { it.id })
    }

    @Test fun withoutSettingsOrSuggestionNothingIsWritten() {
        store.insert(suggestion("a", 360, 720))
        assertEquals(IsfAcceptOutcome.Refused(pending().single(), "profile.missing"), actions.accept("a", profiles, operations))
        assertEquals(IsfAcceptOutcome.Refused(null, IsfSuggestionActions.NOT_FOUND), actions.accept("x", profiles, operations))
        assertEquals("Esa sugerencia ya no existe.", IsfSuggestionText.outcome(actions.accept("x", profiles, operations)))
        assertTrue(repository.versions.isEmpty())
    }

    @Test fun discardingMarksItRejectedAndChangesNothingElse() {
        seed(listOf(TimeSegment(0, 1440, entered("50"))))
        val version = (profiles.readState() as ProfileGateState.Evaluated).latest.version
        store.insert(suggestion("a", 360, 720))
        val discarded = actions.discard("a") as IsfSuggestionResolve.Resolved
        assertEquals(IsfSuggestionStatus.REJECTED, discarded.suggestion.status)
        assertNull(discarded.suggestion.appliedIsf)
        assertEquals("Sugerencia descartada.", IsfSuggestionText.discarded(discarded))
        assertEquals("Esta sugerencia ya estaba descartada.", IsfSuggestionText.discarded(actions.discard("a")))
        assertEquals(IsfAcceptOutcome.AlreadyDecided(discarded.suggestion), actions.accept("a", profiles, operations))
        assertEquals(version, (profiles.readState() as ProfileGateState.Evaluated).latest.version)
        val view = IsfSuggestionText.view(store.read(), madrid, IsfSuggestionState()) as IsfSuggestionsView.Listed
        assertTrue(view.pending.isEmpty())
        assertEquals(listOf("04/12/2026 · Mañana (06:00–12:00) · 50 → 55 · descartada el 04/12/2026"), view.resolved)
    }

    /** ADR 0081: only the last ten decided are listed; the count in the title still counts them all. */
    @Test fun theResolvedListShowsOnlyTheTenLastDecided() {
        repeat(12) { index ->
            now += 60_000L
            store.insert(suggestion("r$index", 360, 720))
            actions.discard("r$index")
        }
        val view = IsfSuggestionText.view(store.read(), madrid, IsfSuggestionState()) as IsfSuggestionsView.Listed
        assertEquals("Resueltas (12)", view.resolvedTitle)
        assertEquals(10, view.resolved.size)
        assertEquals("Se muestran las 10 resueltas más recientes de 12.", view.resolvedNote)
        assertEquals(12, (store.read() as IsfSuggestionRead.Available).resolved.size)
        // Below the size nothing is said.
        val few = IsfSuggestionText.view(IsfSuggestionRead.Available((store.read() as IsfSuggestionRead.Available)
            .suggestions.take(3)), madrid, IsfSuggestionState()) as IsfSuggestionsView.Listed
        assertEquals(3, few.resolved.size)
        assertNull(few.resolvedNote)
    }

    @Test fun theNoticeButtonsUseTheSameUseCases() {
        seed(listOf(TimeSegment(0, 1440, entered("50"))))
        store.insert(suggestion("a", 360, 720))
        store.insert(suggestion("b", 720, 1080))
        var opened = 0
        val settings = { opened++; profiles to operations }
        assertEquals("Sugerencia descartada.", IsfSuggestionNoticeActions.handle(IsfSuggestionNoticeActions.DISCARD, "b", actions, settings))
        assertEquals(0, opened)
        assertEquals("Ajustes actualizados: el ISF de Mañana (06:00–12:00) ahora es 55.",
            IsfSuggestionNoticeActions.handle(IsfSuggestionNoticeActions.ACCEPT, "a", actions, settings))
        assertEquals(1, opened)
        assertNull(IsfSuggestionNoticeActions.handle("other", "a", actions, settings))
        assertFalse(pending().any())
    }

    @Test fun theRangeEditKeepsEveryOtherSegmentAndRefusesWhatItCannotWrite() {
        val base = content(listOf(TimeSegment(0, 360, entered("40")), TimeSegment(360, 1440, entered("50"))))
        val edited = IsfRangeEdits.apply(base, 0, 360, 40.0, 50.0) as IsfRangeEdit.Changed
        assertEquals(listOf(TimeSegment(0, 1440, entered("50"))),
            edited.content.schedule(ProfileParameter.INSULIN_SENSITIVITY).segments)
        assertEquals("55", IsfRangeEdits.text(55.0))
        assertEquals("52.5", IsfRangeEdits.text(52.5))
        assertEquals(IsfRangeEdit.Refused(IsfRangeEdits.NOT_REPRESENTABLE), IsfRangeEdits.apply(base, 0, 360, 40.0, 40.123))
        val unset = content(listOf(TimeSegment(0, 360, ProfileValue.NotConfigured), TimeSegment(360, 1440, entered("50"))))
        assertEquals(IsfRangeEdit.Refused(IsfRangeEdits.VALUE_CHANGED, listOf("")), IsfRangeEdits.apply(unset, 0, 360, 40.0, 44.0))
    }
}
