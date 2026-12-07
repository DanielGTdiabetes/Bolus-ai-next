package org.bolusai.profile

import kotlin.test.*

/** Content schema 7: the Warsaw strategy as a profile declaration without a default (ADR 0048). Synthetic values. */
class ProfileWarsawStrategyTest {
    /** A schema 6 content, as the owner's settings were saved before ADR 0048. */
    private fun schema6() = content().withLimit(ProfileLimit.DUAL_PERCENT_NOW, entered("70"))

    @Test fun theCodesAreTheLegacyRequestValues() {
        assertEquals(listOf("auto", "normal"), WarsawStrategyCode.entries.map { it.code })
        assertEquals(WarsawStrategyCode.NORMAL, WarsawStrategyCode.fromCode("normal"))
        assertNull(WarsawStrategyCode.fromCode("Auto"))
    }

    @Test fun newProfilesStartNotChosenAndEarlierSchemasKeepItUnknown() {
        val empty = ProfileContent.empty()
        assertEquals(12, empty.schemaVersion)
        // Legacy would send `auto` with each request; here nothing is chosen.
        assertEquals(Setting.NotConfigured, empty.warsawStrategy)
        (1..6).forEach { assertFalse(ProfileCatalog.hasWarsawStrategy(it), "$it") }
        assertTrue(ProfileCatalog.hasWarsawStrategy(7))
        assertEquals(ProfileCatalog.limits(6), ProfileCatalog.limits(7))
        val old = schema6()
        assertEquals(6, old.schemaVersion)
        assertNull(old.warsawStrategy)
        assertFalse("warsaw_strategy" in ProfileCodec.encode(old))
        assertTrue("schema=6" in ProfileCodec.encode(old).lines())
    }

    @Test fun aContentMustHaveTheStrategyExactlyWhenItsSchemaDoes() {
        assertFailsWith<IllegalArgumentException> {
            ProfileContent(6, mgdl, madrid, content().schedules, ProfileCatalog.unconfiguredLimits(6),
                Setting.NotConfigured, Setting.NotConfigured)
        }
        assertFailsWith<IllegalArgumentException> {
            ProfileContent(7, mgdl, madrid, content().schedules, ProfileCatalog.unconfiguredLimits(7),
                Setting.NotConfigured, null)
        }
    }

    @Test fun choosingOneMovesToSchemaSevenAndNothingElseIsFilledIn() {
        for (start in listOf(content(), schema6())) {
            val next = start.withWarsawStrategy(Setting.Declared(WarsawStrategyCode.NORMAL))
            assertEquals(7, next.schemaVersion)
            assertEquals(Setting.Declared(WarsawStrategyCode.NORMAL), next.warsawStrategy)
            start.limits.forEach { (limit, value) -> assertEquals(value, next.limit(limit), limit.code) }
            (next.limits.keys - start.limits.keys).forEach { assertEquals(ProfileValue.NotConfigured, next.limit(it), it.code) }
            assertEquals(start.insulinCurve ?: Setting.NotConfigured, next.insulinCurve)
        }
        // Clearing on a schema without it changes nothing.
        val old = schema6()
        assertSame(old, old.withWarsawStrategy(Setting.NotConfigured))
    }

    @Test fun theEditorReturnsToTheStartSchemaWhenTheChoiceIsCleared() {
        val start = schema6()
        val editor = ProfileEditor(1, start, start, null)
        val chosen = editor.withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO))
        assertEquals(7, chosen.content.schemaVersion)
        assertTrue(chosen.changed)
        val cleared = chosen.withWarsawStrategy(Setting.NotConfigured)
        assertEquals(start, cleared.content)
        assertFalse(cleared.changed)
        // A declared strategy keeps schema 7 when another field is cleared.
        assertEquals(7, chosen.withLimit(ProfileLimit.DUAL_PERCENT_NOW, ProfileValue.NotConfigured).content.schemaVersion)
    }

    @Test fun theCanonicalTextCarriesItAndOlderTextsAreUnchanged() {
        val content = schema6().withWarsawStrategy(Setting.Declared(WarsawStrategyCode.AUTO))
        val text = ProfileCodec.encode(content)
        assertTrue("schema=7" in text.lines())
        assertTrue("warsaw_strategy=auto" in text.lines())
        // After the insulin curve, before the schedules.
        assertTrue(text.indexOf("insulin_curve=") < text.indexOf("warsaw_strategy=") &&
            text.indexOf("warsaw_strategy=") < text.indexOf("parameter="))
        assertEquals(content, ProfileCodec.decode(text))
        val notChosen = ProfileCodec.encode(content.withWarsawStrategy(Setting.NotConfigured))
        assertTrue("warsaw_strategy=~" in notChosen.lines())
        assertNotEquals(ProfileCodec.sha256(content), ProfileCodec.sha256(content.withWarsawStrategy(Setting.NotConfigured)))
        assertNotEquals(ProfileCodec.sha256(content),
            ProfileCodec.sha256(content.withWarsawStrategy(Setting.Declared(WarsawStrategyCode.NORMAL))))
        // Strict decoding: unknown or differently spelled codes, a missing line or a line on schema 6.
        listOf(
            text.replace("warsaw_strategy=auto", "warsaw_strategy=dual"),
            text.replace("warsaw_strategy=auto", "warsaw_strategy=AUTO"),
            text.replace("warsaw_strategy=auto\n", ""),
            ProfileCodec.encode(schema6()).replace("insulin_curve=~\n", "insulin_curve=~\nwarsaw_strategy=auto\n"),
        ).forEach { assertNull(ProfileCodec.decode(it), it) }
    }

    @Test fun theStrategyNeverBlocksCompletenessAndIsSavedOnceAndCarried() {
        val repository = MemoryProfileRepository()
        val useCases = profiles(repository)
        val fresh = ProfileContent.empty()
        val complete = fresh.copy(glucoseUnit = mgdl, timeZone = madrid, schedules = content().schedules)
        assertEquals(ProfileCompleteness.Complete, complete.completeness(knownZones))
        useCases.saved(ProfileEditor(0, fresh, schema6(), null))
        val v2 = useCases.saved(useCases.edit(useCases.loaded()).withWarsawStrategy(Setting.Declared(WarsawStrategyCode.NORMAL)))
        assertEquals(7, v2.content.schemaVersion)
        val editor = useCases.edit(useCases.loaded())
        val v3 = useCases.saved(editor.with(editor.content.withDayValue(ProfileParameter.CARB_RATIO, entered("12")).content()))
        assertEquals(Setting.Declared(WarsawStrategyCode.NORMAL), v3.content.warsawStrategy)
    }
}
