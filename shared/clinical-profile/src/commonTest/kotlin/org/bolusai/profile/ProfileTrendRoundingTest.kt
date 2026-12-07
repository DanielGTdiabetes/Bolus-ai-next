package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0090: the switch and the maximum change of the rounding by the sensor arrow in content schema 11. No stored
 * default, no clinical range: the switch is 0 or 1 and, on, the maximum is entered and above 0. Synthetic values.
 */
class ProfileTrendRoundingTest {
    private val fields = TrendRoundingSettings.FIELDS

    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    private fun trendRounding(vararg values: Pair<ProfileLimit, String?>): ProfileContent =
        values.fold(schema(11)) { content, (limit, text) ->
            content.withLimit(limit, text?.let { entered(it) } ?: ProfileValue.NotConfigured)
        }

    @Test fun theFieldsAreTheSwitchAndTheMaximumChangeInUnits() {
        assertEquals(listOf("trend_rounding_enabled", "trend_rounding_max_change"), fields.map { it.code })
        assertEquals(listOf("0/1", "U"), fields.map { it.unitLabel(Setting.NotConfigured) })
        assertTrue(ProfileLimit.TREND_ROUNDING_ENABLED.wholeNumber)
        assertFalse(ProfileLimit.TREND_ROUNDING_MAX_CHANGE.wholeNumber)
        assertTrue(fields.none { it.glucoseDependent })
        assertTrue(ProfileLimit.TREND_ROUNDING_MAX_CHANGE.accepts(entered("0.25")))
    }

    @Test fun schemaElevenAddsThemAndEverySchemaBeforeKeepsThemUnknown() {
        // ADR 0095 and 0096: schemas 12 and 13 came after, with the carb curve and the basal adjustment.
        assertEquals(13, ProfileCatalog.CURRENT_SCHEMA)
        assertEquals(ProfileCatalog.limits(10).orEmpty() + fields, ProfileCatalog.limits(11))
        val empty = ProfileContent.empty()
        // Legacy would start off with 0.5 U; here nothing is configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
        (1..10).forEach { version -> fields.forEach { assertNull(schema(version).limit(it), "$version ${it.code}") } }
        assertEquals(SettingRead.Unavailable("profile.trend_rounding_enabled.not_in_schema"), TrendRoundingSettings.enabled(schema(10)))
        assertEquals(SettingRead.Unavailable("profile.trend_rounding_max_change.not_in_schema"), TrendRoundingSettings.maxChange(schema(10)))
        assertEquals(SettingRead.Unavailable("profile.trend_rounding_enabled.not_configured"), TrendRoundingSettings.enabled(empty))
        // Not in the schema or not configured is the ordinary rounding, never a guessed switch.
        assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(schema(10)))
        assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(empty))
        assertEquals(emptyMap(), TrendRoundingSettings.problems(schema(10)))
        assertEquals(emptyMap(), TrendRoundingSettings.problems(empty))
    }

    /** The forward migration: a stored schema 10 version is read unchanged, complete and with the rounding off. */
    @Test fun aStoredSchemaTenProfileStaysCompleteAndIsNotFilledIn() {
        val ten = schema(10).withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("15"))
        assertEquals(10, ten.schemaVersion)
        assertEquals(ProfileCompleteness.Complete, ten.completeness(knownZones))
        val editor = ProfileEditor(1, ten, ten, null)
        assertFalse(editor.changed)
        assertEquals(emptyMap(), editor.trendRoundingProblems)
        assertEquals(ten, ProfileCodec.decode(ProfileCodec.encode(ten)))
        assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(ten))
    }

    @Test fun enteringOneMovesToSchemaElevenKeepingEverythingElseAndClearingGoesBack() {
        val ten = schema(10).withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("15"))
        val editor = ProfileEditor(1, ten, ten, null).withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("0"))
        assertEquals(11, editor.content.schemaVersion)
        assertEquals(entered("15"), editor.content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(ProfileValue.NotConfigured, editor.content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE))
        assertEquals(ten, editor.withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, ProfileValue.NotConfigured).content)
    }

    @Test fun theReaderGivesOffOnOrTheCauseOfASwitchOnThatCannotBeRead() {
        assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "0")))
        assertEquals(TrendRoundingProfile.Off, TrendRoundingSettings.read(
            trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "0", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0.5")))
        assertEquals(TrendRoundingProfile.On(decimal("0.5")), TrendRoundingSettings.read(
            trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0.5")))
        assertEquals(TrendRoundingProfile.Unavailable("profile.trend_rounding_max_change.not_configured"),
            TrendRoundingSettings.read(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1")))
        assertEquals(TrendRoundingProfile.Unavailable("profile.trend_rounding_max_change.invalid"), TrendRoundingSettings.read(
            trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0")))
        assertEquals(TrendRoundingProfile.Unavailable("profile.trend_rounding_enabled.invalid"),
            TrendRoundingSettings.read(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "2")))
    }

    @Test fun anIncoherentSettingIsRefusedAndNeverStored() {
        assertEquals(mapOf(ProfileLimit.TREND_ROUNDING_ENABLED to ProfileFailure.TREND_ROUNDING_SWITCH_INVALID),
            TrendRoundingSettings.problems(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "2")))
        assertEquals(mapOf(ProfileLimit.TREND_ROUNDING_MAX_CHANGE to ProfileFailure.TREND_ROUNDING_REQUIRED),
            TrendRoundingSettings.problems(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1")))
        assertEquals(mapOf(ProfileLimit.TREND_ROUNDING_MAX_CHANGE to ProfileFailure.TREND_ROUNDING_NOT_POSITIVE),
            TrendRoundingSettings.problems(
                trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0")))
        // Off, the maximum is not checked: it may stay empty.
        assertEquals(emptyMap(), TrendRoundingSettings.problems(trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "0")))

        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile().with(schema(11))
        assertEquals(ProfileSave.Failed(ProfileFailure.TREND_ROUNDING_REQUIRED),
            profiles.save(start.withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("1"))))
        assertEquals(0, repository.versions.size)
        // No range is invented: any maximum above 0 is the user's.
        val saved = profiles.saved(start.withLimit(ProfileLimit.TREND_ROUNDING_ENABLED, entered("1"))
            .withLimit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, entered("3")))
        assertEquals(11, saved.content.schemaVersion)
        assertEquals(TrendRoundingProfile.On(decimal("3")), TrendRoundingSettings.read(saved.content))
    }

    @Test fun theFormProposesHalfAUnitOnlyWhereNothingIsEntered() {
        assertEquals(mapOf(ProfileLimit.TREND_ROUNDING_MAX_CHANGE to decimal("0.5")), TrendRoundingFormStart.VALUES)
        val ten = schema(10)
        val proposed = ProfileEditor(1, ten, ten, null).withTrendRoundingStartingValues()
        assertEquals(11, proposed.content.schemaVersion)
        assertEquals(entered("0.5"), proposed.content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE))
        // The switch is never proposed, and nothing is stored until a save.
        assertEquals(ProfileValue.NotConfigured, proposed.content.limit(ProfileLimit.TREND_ROUNDING_ENABLED))
        assertEquals(ten, proposed.start)
        val typed = ProfileEditor(1, ten, ten, null).withLimit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE, entered("1"))
        assertEquals(entered("1"), typed.withTrendRoundingStartingValues().content.limit(ProfileLimit.TREND_ROUNDING_MAX_CHANGE))
        assertEquals(emptyMap(), TrendRoundingFormStart.proposals(typed.content))
        // Readers never apply it.
        assertEquals(SettingRead.Unavailable("profile.trend_rounding_max_change.not_in_schema"), TrendRoundingSettings.maxChange(ten))
    }

    @Test fun theCanonicalTextCarriesThemAndASchemaTenTextDidNotChange() {
        val content = trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "0.5")
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=11", "limit=trend_rounding_enabled:1", "limit=trend_rounding_max_change:0.5")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        val old = ProfileCodec.encode(schema(10))
        assertFalse(old.contains("trend_rounding"))
        assertTrue("schema=10" in old.lines())
        assertNull(ProfileCodec.decode(old.replace("limit=dual_auto_fat:~", "limit=dual_auto_fat:~\nlimit=trend_rounding_enabled:1")))
        assertFalse(ProfileCodec.sha256(content) == ProfileCodec.sha256(
            trendRounding(ProfileLimit.TREND_ROUNDING_ENABLED to "1", ProfileLimit.TREND_ROUNDING_MAX_CHANGE to "1")))
    }
}
