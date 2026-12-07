package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR 0072: Autosens settings in content schema 9. No stored default, no clinical range, coherence only. */
class ProfileAutosensTest {
    private val fields = AutosensSettings.FIELDS

    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    private fun autosens(vararg values: Pair<ProfileLimit, String?>): ProfileContent =
        values.fold(schema(9)) { content, (limit, text) ->
            content.withLimit(limit, text?.let { entered(it) } ?: ProfileValue.NotConfigured)
        }

    private val on = arrayOf(ProfileLimit.AUTOSENS_ENABLED to "1", ProfileLimit.AUTOSENS_MIN_RATIO to "0.7",
        ProfileLimit.AUTOSENS_MAX_RATIO to "1.2", ProfileLimit.CARB_ABSORPTION to "180")

    @Test fun theFieldsAreTheSwitchTheRatiosTheDailyDoseAndTheAbsorption() {
        assertEquals(listOf("autosens_enabled", "autosens_min_ratio", "autosens_max_ratio", "tdd_typical", "carb_absorption"),
            fields.map { it.code })
        assertEquals(listOf("0/1", "×", "×", "U", "min"), fields.map { it.unitLabel(Setting.NotConfigured) })
        assertEquals(listOf(true, false, false, false, true), fields.map { it.wholeNumber })
        assertTrue(fields.none { it.glucoseDependent })
        assertFalse(ProfileLimit.CARB_ABSORPTION.accepts(entered("180.5")))
        assertFalse(ProfileLimit.AUTOSENS_ENABLED.accepts(entered("0.5")))
    }

    @Test fun schemaNineAddsThemAndEverySchemaBeforeKeepsThemUnknown() {
        // ADR 0089, 0090, 0095 and 0096: schemas 10 to 13 came after (automatic dual, arrow rounding, carb curve, basal
        // adjustment).
        assertEquals(13, ProfileCatalog.CURRENT_SCHEMA)
        assertEquals(ProfileCatalog.limits(8).orEmpty() + fields, ProfileCatalog.limits(9))
        val empty = ProfileContent.empty()
        // Legacy would read off, 0.7, 1.2, no daily dose and 180 min; here nothing is configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
        (1..8).forEach { version -> fields.forEach { assertNull(schema(version).limit(it), "$version ${it.code}") } }
        assertEquals(SettingRead.Unavailable("profile.autosens_enabled.not_in_schema"), AutosensSettings.enabled(schema(8)))
        assertEquals(SettingRead.Unavailable("profile.autosens_enabled.not_configured"), AutosensSettings.enabled(empty))
        assertEquals(AutosensProfile.Unavailable("profile.autosens_enabled.not_in_schema"), AutosensSettings.read(schema(8)))
        assertEquals(emptyMap(), AutosensSettings.problems(schema(8)))
        assertEquals(emptyMap(), AutosensSettings.problems(empty))
    }

    @Test fun aStoredSchemaEightProfileStaysCompleteAndIsNotFilledIn() {
        val eight = schema(8)
        assertEquals(ProfileCompleteness.Complete, eight.completeness(knownZones))
        val editor = ProfileEditor(1, eight, eight, null)
        assertEquals(emptyMap(), editor.autosensProblems)
        assertFalse(editor.changed)
    }

    @Test fun enteringOneMovesToSchemaNineKeepingEverythingElseAndClearingGoesBack() {
        val eight = schema(8).withLimit(ProfileLimit.PRE_BOLUS_WAIT, entered("15"))
        val editor = ProfileEditor(1, eight, eight, null).withLimit(ProfileLimit.TDD_TYPICAL, entered("40"))
        assertEquals(9, editor.content.schemaVersion)
        assertEquals(entered("15"), editor.content.limit(ProfileLimit.PRE_BOLUS_WAIT))
        listOf(ProfileLimit.AUTOSENS_ENABLED, ProfileLimit.AUTOSENS_MIN_RATIO, ProfileLimit.AUTOSENS_MAX_RATIO,
            ProfileLimit.CARB_ABSORPTION).forEach { assertEquals(ProfileValue.NotConfigured, editor.content.limit(it)) }
        assertEquals(eight, editor.withLimit(ProfileLimit.TDD_TYPICAL, ProfileValue.NotConfigured).content)
        assertEquals(9, schema(1).withLimit(ProfileLimit.AUTOSENS_ENABLED, entered("0")).schemaVersion)
    }

    @Test fun theReadersGiveDeclaredValuesOrAStableCause() {
        val content = autosens(*on, ProfileLimit.TDD_TYPICAL to "38.5")
        assertEquals(SettingRead.Provided(true), AutosensSettings.enabled(content))
        assertEquals(SettingRead.Provided(decimal("0.7")), AutosensSettings.minRatio(content))
        assertEquals(SettingRead.Provided(decimal("1.2")), AutosensSettings.maxRatio(content))
        assertEquals(SettingRead.Provided(decimal("38.5")), AutosensSettings.typicalDailyDose(content))
        assertEquals(SettingRead.Provided(180), AutosensSettings.carbAbsorptionMinutes(content))
        assertEquals(AutosensProfile.On(decimal("0.7"), decimal("1.2"), SettingRead.Provided(decimal("38.5")), 180),
            AutosensSettings.read(content))
        assertEquals(SettingRead.Provided(false), AutosensSettings.enabled(autosens(ProfileLimit.AUTOSENS_ENABLED to "0")))
        assertEquals(AutosensProfile.Off, AutosensSettings.read(autosens(ProfileLimit.AUTOSENS_ENABLED to "0")))
        assertEquals(SettingRead.Unavailable("profile.autosens_enabled.invalid"),
            AutosensSettings.enabled(autosens(ProfileLimit.AUTOSENS_ENABLED to "2")))
    }

    @Test fun theDailyDoseMayStayEmptyWhileAutosensIsOn() {
        val content = autosens(*on)
        assertEquals(emptyMap(), AutosensSettings.problems(content))
        assertEquals(AutosensProfile.On(decimal("0.7"), decimal("1.2"),
            SettingRead.Unavailable("profile.tdd_typical.not_configured"), 180), AutosensSettings.read(content))
    }

    @Test fun withAutosensOnTheRatiosAndTheAbsorptionAreRequiredAndCoherent() {
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_REQUIRED,
            ProfileLimit.AUTOSENS_MAX_RATIO to ProfileFailure.AUTOSENS_REQUIRED,
            ProfileLimit.CARB_ABSORPTION to ProfileFailure.AUTOSENS_REQUIRED),
            AutosensSettings.problems(autosens(ProfileLimit.AUTOSENS_ENABLED to "1")))
        assertEquals(AutosensProfile.Unavailable("profile.autosens_min_ratio.not_configured"),
            AutosensSettings.read(autosens(ProfileLimit.AUTOSENS_ENABLED to "1")))
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_NOT_POSITIVE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "0")))
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MAX_RATIO to ProfileFailure.AUTOSENS_NOT_POSITIVE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MAX_RATIO to "0")))
        assertEquals(mapOf(ProfileLimit.CARB_ABSORPTION to ProfileFailure.AUTOSENS_NOT_POSITIVE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.CARB_ABSORPTION to "0")))
        assertEquals(mapOf(ProfileLimit.TDD_TYPICAL to ProfileFailure.AUTOSENS_NOT_POSITIVE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.TDD_TYPICAL to "0")))
        val reversed = autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1.3")
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_MIN_ABOVE_MAX),
            AutosensSettings.problems(reversed))
        assertEquals(AutosensProfile.Unavailable("profile.autosens_min_ratio.invalid"), AutosensSettings.read(reversed))
        // Equal bounds are Legacy-valid (`min_ratio > max_ratio` is the invalid case); a decimal compare, not text.
        // ADR 0084: equal bounds must be the neutral 1 (1.2 and 1.2 now leave out «sin ajuste», see below).
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1",
            ProfileLimit.AUTOSENS_MAX_RATIO to "1")))
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "0.95",
            ProfileLimit.AUTOSENS_MAX_RATIO to "10")))
    }

    /** ADR 0084: minimum ≤ 1 ≤ maximum, so «sin ajuste» is always within the bounds. 1 is the neutral ratio. */
    @Test fun theBoundsMustHoldTheNeutralRatio() {
        assertEquals("1", AutosensSettings.NEUTRAL_RATIO.text)
        val minAbove = autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1.05")
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE),
            AutosensSettings.problems(minAbove))
        val maxBelow = autosens(*on, ProfileLimit.AUTOSENS_MAX_RATIO to "0.95")
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MAX_RATIO to ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE),
            AutosensSettings.problems(maxBelow))
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1.2")))
        // Reversed bounds keep their own cause; zero keeps its own.
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to ProfileFailure.AUTOSENS_MIN_ABOVE_MAX),
            AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1.3")))
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MAX_RATIO to ProfileFailure.AUTOSENS_NOT_POSITIVE),
            AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MAX_RATIO to "0")))
        // 1 on either side is allowed.
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MIN_RATIO to "1")))
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(*on, ProfileLimit.AUTOSENS_MAX_RATIO to "1")))
        // Off or unknown: nothing more is checked, as for every other coherence rule.
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(ProfileLimit.AUTOSENS_ENABLED to "0",
            ProfileLimit.AUTOSENS_MIN_RATIO to "1.05", ProfileLimit.AUTOSENS_MAX_RATIO to "1.2")))
        // Saved before ADR 0084: read as declared, so the engine refuses them with its own cause and Bolo says so.
        assertEquals(AutosensProfile.On(decimal("1.05"), decimal("1.2"),
            SettingRead.Unavailable("profile.tdd_typical.not_configured"), 180), AutosensSettings.read(minAbove))
        assertEquals(AutosensProfile.On(decimal("0.7"), decimal("0.95"),
            SettingRead.Unavailable("profile.tdd_typical.not_configured"), 180), AutosensSettings.read(maxBelow))
    }

    @Test fun withAutosensOffOrUnknownTheOtherFieldsMayBeBlankOrAnything() {
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(ProfileLimit.AUTOSENS_ENABLED to "0")))
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(ProfileLimit.AUTOSENS_ENABLED to "0",
            ProfileLimit.AUTOSENS_MIN_RATIO to "1.3", ProfileLimit.AUTOSENS_MAX_RATIO to "0")))
        assertEquals(emptyMap(), AutosensSettings.problems(autosens(ProfileLimit.TDD_TYPICAL to "40")))
        assertEquals(mapOf(ProfileLimit.AUTOSENS_ENABLED to ProfileFailure.AUTOSENS_SWITCH_INVALID),
            AutosensSettings.problems(autosens(ProfileLimit.AUTOSENS_ENABLED to "2")))
    }

    @Test fun saveRefusesIncoherentSettingsAndStoresCoherentOnesExactly() {
        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile().with(schema(9))
        assertEquals(ProfileSave.Failed(ProfileFailure.AUTOSENS_REQUIRED),
            profiles.save(start.withLimit(ProfileLimit.AUTOSENS_ENABLED, entered("1"))))
        assertEquals(0, repository.versions.size)
        // ADR 0084: bounds that leave out 1 are never stored.
        assertEquals(ProfileSave.Failed(ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE), profiles.save(
            (on + (ProfileLimit.AUTOSENS_MAX_RATIO to "0.9")).fold(start) { editor, (limit, text) -> editor.withLimit(limit, entered(text)) }))
        assertEquals(0, repository.versions.size)
        val saved = profiles.saved(on.fold(start) { editor, (limit, text) -> editor.withLimit(limit, entered(text)) })
        assertEquals(9, saved.content.schemaVersion)
        assertEquals(ProfileValue.NotConfigured, saved.content.limit(ProfileLimit.TDD_TYPICAL))
        assertEquals(AutosensProfile.On(decimal("0.7"), decimal("1.2"),
            SettingRead.Unavailable("profile.tdd_typical.not_configured"), 180), AutosensSettings.read(saved.content))
    }

    @Test fun theFormStartsFromTheLegacyValuesOnlyWhereNothingIsEntered() {
        assertEquals(mapOf(ProfileLimit.AUTOSENS_MIN_RATIO to decimal("0.7"), ProfileLimit.AUTOSENS_MAX_RATIO to decimal("1.2"),
            ProfileLimit.CARB_ABSORPTION to decimal("180")), AutosensFormStart.VALUES)
        val eight = schema(8)
        val editor = ProfileEditor(1, eight, eight, null)
        val proposed = editor.withAutosensStartingValues()
        assertEquals(9, proposed.content.schemaVersion)
        assertEquals(entered("0.7"), proposed.content.limit(ProfileLimit.AUTOSENS_MIN_RATIO))
        assertEquals(entered("1.2"), proposed.content.limit(ProfileLimit.AUTOSENS_MAX_RATIO))
        assertEquals(entered("180"), proposed.content.limit(ProfileLimit.CARB_ABSORPTION))
        // Neither the switch nor the daily dose is proposed; nothing is stored until a save.
        assertEquals(ProfileValue.NotConfigured, proposed.content.limit(ProfileLimit.AUTOSENS_ENABLED))
        assertEquals(ProfileValue.NotConfigured, proposed.content.limit(ProfileLimit.TDD_TYPICAL))
        assertEquals(eight, proposed.start)
        // An entered value always wins.
        val typed = ProfileEditor(1, eight, eight, null).withLimit(ProfileLimit.AUTOSENS_MAX_RATIO, entered("1.5"))
        assertEquals(entered("1.5"), typed.withAutosensStartingValues().content.limit(ProfileLimit.AUTOSENS_MAX_RATIO))
        assertEquals(setOf(ProfileLimit.AUTOSENS_MIN_RATIO, ProfileLimit.CARB_ABSORPTION),
            AutosensFormStart.proposals(typed.content).keys)
        assertEquals(emptyMap(), AutosensFormStart.proposals(autosens(*on)))
        // Storage and readers never apply them: a version without the section still reads as unknown.
        assertEquals(SettingRead.Unavailable("profile.autosens_min_ratio.not_in_schema"), AutosensSettings.minRatio(eight))
        assertEquals(SettingRead.Unavailable("profile.carb_absorption.not_configured"),
            AutosensSettings.carbAbsorptionMinutes(ProfileContent.empty()))
    }

    @Test fun theCanonicalTextCarriesThemAndASchemaEightTextDidNotChange() {
        val content = autosens(*on)
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=9", "limit=autosens_enabled:1", "limit=autosens_min_ratio:0.7",
            "limit=autosens_max_ratio:1.2", "limit=carb_absorption:180", "limit=tdd_typical:~")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        val old = ProfileCodec.encode(schema(8))
        assertFalse(old.contains("autosens") || old.contains("tdd_typical") || old.contains("carb_absorption"))
        assertTrue("schema=8" in old.lines())
        // A schema 8 text with an Autosens line is not a schema 8 text: never read.
        assertNull(ProfileCodec.decode(old.replace("limit=dual_default:~", "limit=autosens_enabled:1\nlimit=dual_default:~")))
        assertFalse(ProfileCodec.sha256(content) == ProfileCodec.sha256(autosens(*on, ProfileLimit.TDD_TYPICAL to "40")))
    }
}
