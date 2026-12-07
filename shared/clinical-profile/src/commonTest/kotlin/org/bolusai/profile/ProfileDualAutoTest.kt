package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR 0089: the amounts of the automatic dual bolus in content schema 10. No stored default, no clinical range: an
 * entered amount is above 0, an empty one switches that nutrient off. Synthetic values.
 */
class ProfileDualAutoTest {
    private val fields = DualAutoSettings.FIELDS

    private fun schema(version: Int) =
        ProfileContent(version, mgdl, madrid, ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })

    private fun dualAuto(vararg values: Pair<ProfileLimit, String?>): ProfileContent =
        values.fold(schema(10)) { content, (limit, text) ->
            content.withLimit(limit, text?.let { entered(it) } ?: ProfileValue.NotConfigured)
        }

    @Test fun theFieldsAreTheGramsOfFatAndOfProtein() {
        assertEquals(listOf("dual_auto_fat", "dual_auto_protein"), fields.map { it.code })
        assertEquals(listOf("g", "g"), fields.map { it.unitLabel(Setting.NotConfigured) })
        // Grams of a meal may carry decimals, as the amounts typed in Bolo.
        assertTrue(fields.none { it.wholeNumber || it.glucoseDependent })
        assertTrue(ProfileLimit.DUAL_AUTO_FAT.accepts(entered("17.5")))
    }

    @Test fun schemaTenAddsThemAndEverySchemaBeforeKeepsThemUnknown() {
        // ADR 0090, 0095 and 0096: schemas 11 to 13 came after (arrow rounding, carb curve, basal adjustment).
        assertEquals(13, ProfileCatalog.CURRENT_SCHEMA)
        assertEquals(ProfileCatalog.limits(9).orEmpty() + fields, ProfileCatalog.limits(10))
        val empty = ProfileContent.empty()
        // The web of Legacy would use 15 g and 20 g; here nothing is configured.
        fields.forEach { assertEquals(ProfileValue.NotConfigured, empty.limit(it), it.code) }
        (1..9).forEach { version -> fields.forEach { assertNull(schema(version).limit(it), "$version ${it.code}") } }
        assertEquals(SettingRead.Unavailable("profile.dual_auto_fat.not_in_schema"), DualAutoSettings.fatGrams(schema(9)))
        assertEquals(SettingRead.Unavailable("profile.dual_auto_protein.not_in_schema"), DualAutoSettings.proteinGrams(schema(9)))
        assertEquals(SettingRead.Unavailable("profile.dual_auto_fat.not_configured"), DualAutoSettings.fatGrams(empty))
        assertEquals(emptyMap(), DualAutoSettings.problems(schema(9)))
        assertEquals(emptyMap(), DualAutoSettings.problems(empty))
    }

    /** The forward migration: a stored schema 9 version is read unchanged, complete and with both amounts unknown. */
    @Test fun aStoredSchemaNineProfileStaysCompleteAndIsNotFilledIn() {
        val nine = schema(9).withLimit(ProfileLimit.DUAL_DEFAULT, entered("0"))
        assertEquals(9, nine.schemaVersion)
        assertEquals(ProfileCompleteness.Complete, nine.completeness(knownZones))
        val editor = ProfileEditor(1, nine, nine, null)
        assertFalse(editor.changed)
        assertEquals(emptyMap(), editor.dualAutoProblems)
        assertEquals(nine, ProfileCodec.decode(ProfileCodec.encode(nine)))
    }

    @Test fun enteringOneMovesToSchemaTenKeepingEverythingElseAndClearingGoesBack() {
        val nine = schema(9).withLimit(ProfileLimit.DUAL_DEFAULT, entered("0"))
        val editor = ProfileEditor(1, nine, nine, null).withLimit(ProfileLimit.DUAL_AUTO_PROTEIN, entered("30"))
        assertEquals(10, editor.content.schemaVersion)
        assertEquals(entered("0"), editor.content.limit(ProfileLimit.DUAL_DEFAULT))
        assertEquals(ProfileValue.NotConfigured, editor.content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(nine, editor.withLimit(ProfileLimit.DUAL_AUTO_PROTEIN, ProfileValue.NotConfigured).content)
        assertEquals(10, schema(1).withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("25")).schemaVersion)
    }

    @Test fun theReadersGiveTheDeclaredAmountsOrAStableCause() {
        val content = dualAuto(ProfileLimit.DUAL_AUTO_FAT to "25", ProfileLimit.DUAL_AUTO_PROTEIN to "32.5")
        assertEquals(SettingRead.Provided(decimal("25")), DualAutoSettings.fatGrams(content))
        assertEquals(SettingRead.Provided(decimal("32.5")), DualAutoSettings.proteinGrams(content))
        val fatOnly = dualAuto(ProfileLimit.DUAL_AUTO_FAT to "25")
        assertEquals(SettingRead.Unavailable("profile.dual_auto_protein.not_configured"), DualAutoSettings.proteinGrams(fatOnly))
        assertEquals(emptyMap(), DualAutoSettings.problems(fatOnly))
    }

    @Test fun anAmountOfZeroIsRefusedAndNeverStored() {
        assertEquals(mapOf(ProfileLimit.DUAL_AUTO_FAT to ProfileFailure.DUAL_AUTO_NOT_POSITIVE),
            DualAutoSettings.problems(dualAuto(ProfileLimit.DUAL_AUTO_FAT to "0", ProfileLimit.DUAL_AUTO_PROTEIN to "20")))
        assertEquals(mapOf(ProfileLimit.DUAL_AUTO_FAT to ProfileFailure.DUAL_AUTO_NOT_POSITIVE,
            ProfileLimit.DUAL_AUTO_PROTEIN to ProfileFailure.DUAL_AUTO_NOT_POSITIVE),
            DualAutoSettings.problems(dualAuto(ProfileLimit.DUAL_AUTO_FAT to "0",ProfileLimit.DUAL_AUTO_PROTEIN to "0")))
        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile().with(schema(10))
        assertEquals(ProfileSave.Failed(ProfileFailure.DUAL_AUTO_NOT_POSITIVE),
            profiles.save(start.withLimit(ProfileLimit.DUAL_AUTO_PROTEIN, entered("0"))))
        assertEquals(0, repository.versions.size)
        // No upper range is invented: the owner raises them as he likes.
        val saved = profiles.saved(start.withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("40"))
            .withLimit(ProfileLimit.DUAL_AUTO_PROTEIN, entered("200")))
        assertEquals(10, saved.content.schemaVersion)
        assertEquals(SettingRead.Provided(decimal("40")), DualAutoSettings.fatGrams(saved.content))
        assertEquals(SettingRead.Provided(decimal("200")), DualAutoSettings.proteinGrams(saved.content))
    }

    @Test fun theFormStartsFromTheAmountsOfTheWebOnlyWhereNothingIsEntered() {
        assertEquals(mapOf(ProfileLimit.DUAL_AUTO_FAT to decimal("15"), ProfileLimit.DUAL_AUTO_PROTEIN to decimal("20")),
            DualAutoFormStart.VALUES)
        val nine = schema(9)
        val proposed = ProfileEditor(1, nine, nine, null).withDualAutoStartingValues()
        assertEquals(10, proposed.content.schemaVersion)
        assertEquals(entered("15"), proposed.content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(entered("20"), proposed.content.limit(ProfileLimit.DUAL_AUTO_PROTEIN))
        // Nothing is stored until a save: the start is untouched.
        assertEquals(nine, proposed.start)
        // An entered value always wins, so the owner can raise them.
        val raised = ProfileEditor(1, nine, nine, null).withLimit(ProfileLimit.DUAL_AUTO_FAT, entered("30"))
        assertEquals(entered("30"), raised.withDualAutoStartingValues().content.limit(ProfileLimit.DUAL_AUTO_FAT))
        assertEquals(setOf(ProfileLimit.DUAL_AUTO_PROTEIN), DualAutoFormStart.proposals(raised.content).keys)
        // Readers never apply them.
        assertEquals(SettingRead.Unavailable("profile.dual_auto_fat.not_in_schema"), DualAutoSettings.fatGrams(nine))
    }

    @Test fun theCanonicalTextCarriesThemAndASchemaNineTextDidNotChange() {
        val content = dualAuto(ProfileLimit.DUAL_AUTO_FAT to "25")
        val text = ProfileCodec.encode(content)
        for (line in listOf("schema=10", "limit=dual_auto_fat:25", "limit=dual_auto_protein:~")) {
            assertTrue(line in text.lines(), line)
        }
        assertEquals(content, ProfileCodec.decode(text))
        val old = ProfileCodec.encode(schema(9))
        assertFalse(old.contains("dual_auto"))
        assertTrue("schema=9" in old.lines())
        // A schema 9 text with one of these lines is not a schema 9 text: never read.
        assertNull(ProfileCodec.decode(old.replace("limit=dual_default:~", "limit=dual_auto_fat:15\nlimit=dual_default:~")))
        assertFalse(ProfileCodec.sha256(content) == ProfileCodec.sha256(dualAuto(ProfileLimit.DUAL_AUTO_FAT to "30")))
    }
}
