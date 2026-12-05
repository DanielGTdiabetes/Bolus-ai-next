package org.bolusai.mealphoto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings as a plain form, one key per provider, and what the screen says before anything is sent (ADR 0062). */
class PhotoSettingsTest {
    private val openAiKey = "sk-openai-synthetic-OPEN"
    private val claudeKey = "sk-ant-synthetic-CLAU"

    @Test fun claudeIsChosenFirstWithItsModelWrittenAndNoKey() {
        val form = PhotoSettingsForm(PhotoSettings())
        assertEquals(EstimateProvider.ANTHROPIC, form.selected)
        assertEquals("claude-opus-5-5", form.fields(EstimateProvider.ANTHROPIC).model)
        assertEquals("", form.fields(EstimateProvider.OPENAI).model)
        assertEquals("", form.fields(EstimateProvider.OPENAI_COMPATIBLE).model)
        assertEquals(PhotoSettingsForm.KeyState.None, form.keyState(EstimateProvider.ANTHROPIC))
        assertFalse(form.dirty, "the starting text alone is not a change")

        val setup = PhotoSetups.check(PhotoSettings())
        assertEquals(PhotoSetup.NotReady(EstimateProvider.ANTHROPIC, EstimateRejection(EstimateFailure.NO_KEY)), setup)
    }

    @Test fun eachProviderKeepsItsOwnKeyAndModelAcrossChangesOfProvider() {
        val store = VolatilePhotoSettingsStore()
        var form = PhotoSettingsForm(loaded(store))
        form.setNewKey(EstimateProvider.ANTHROPIC, claudeKey)
        assertTrue(store.save(form.change()))

        form = PhotoSettingsForm(loaded(store))
        form.select(EstimateProvider.OPENAI)
        form.setModel(EstimateProvider.OPENAI, "gpt-synthetic")
        form.setNewKey(EstimateProvider.OPENAI, openAiKey)
        assertTrue(store.save(form.change()))

        form = PhotoSettingsForm(loaded(store))
        assertEquals(EstimateProvider.OPENAI, form.selected)
        form.select(EstimateProvider.ANTHROPIC)
        assertTrue(store.save(form.change()))

        val settings = loaded(store)
        assertEquals(EstimateProvider.ANTHROPIC, settings.selected)
        assertEquals(ProviderEntry("claude-opus-5-5", null, true, "CLAU"), settings.entry(EstimateProvider.ANTHROPIC))
        assertEquals(ProviderEntry("gpt-synthetic", null, true, "OPEN"), settings.entry(EstimateProvider.OPENAI))
        assertEquals(ApiKey(claudeKey), (store.key(EstimateProvider.ANTHROPIC) as KeyRead.Present).key)
        assertEquals(ApiKey(openAiKey), (store.key(EstimateProvider.OPENAI) as KeyRead.Present).key)
        assertEquals(PhotoSettingsForm.KeyState.Saved("CLAU"), PhotoSettingsForm(settings).keyState(EstimateProvider.ANTHROPIC))
        assertIs<PhotoSetup.Ready>(PhotoSetups.check(settings))
    }

    @Test fun switchingProvidersInTheFormBeforeSavingNeitherClearsNorMixesFields() {
        val form = PhotoSettingsForm(PhotoSettings())
        form.setNewKey(EstimateProvider.ANTHROPIC, claudeKey)
        form.select(EstimateProvider.OPENAI)
        form.setNewKey(EstimateProvider.OPENAI, openAiKey)
        form.setModel(EstimateProvider.OPENAI, "gpt-synthetic")
        form.select(EstimateProvider.ANTHROPIC)

        assertEquals(claudeKey, form.fields(EstimateProvider.ANTHROPIC).newKey)
        assertEquals(openAiKey, form.fields(EstimateProvider.OPENAI).newKey)
        assertEquals("claude-opus-5-5", form.fields(EstimateProvider.ANTHROPIC).model)
        val change = form.change()
        assertEquals(ApiKey(claudeKey), (change.providers.getValue(EstimateProvider.ANTHROPIC).key as KeyChange.Replace).key)
        assertEquals(ApiKey(openAiKey), (change.providers.getValue(EstimateProvider.OPENAI).key as KeyChange.Replace).key)
        assertEquals(KeyChange.Keep, change.providers.getValue(EstimateProvider.OPENAI_COMPATIBLE).key)
    }

    @Test fun removingOneKeyLeavesTheOther() {
        val store = VolatilePhotoSettingsStore()
        PhotoSettingsForm(loaded(store)).apply {
            setNewKey(EstimateProvider.ANTHROPIC, claudeKey)
            setNewKey(EstimateProvider.OPENAI, openAiKey)
            setModel(EstimateProvider.OPENAI, "gpt-synthetic")
            assertTrue(store.save(change()))
        }
        val form = PhotoSettingsForm(loaded(store))
        form.setRemoveKey(EstimateProvider.ANTHROPIC, true)
        assertEquals(PhotoSettingsForm.KeyState.WillRemove, form.keyState(EstimateProvider.ANTHROPIC))
        assertTrue(form.dirty)
        assertTrue(store.save(form.change()))

        assertEquals(KeyRead.Absent, store.key(EstimateProvider.ANTHROPIC))
        assertIs<KeyRead.Present>(store.key(EstimateProvider.OPENAI))
        assertEquals(ProviderEntry("claude-opus-5-5", null, false, null), loaded(store).entry(EstimateProvider.ANTHROPIC))
        assertEquals(PhotoSetup.NotReady(EstimateProvider.ANTHROPIC, EstimateRejection(EstimateFailure.NO_KEY)),
            PhotoSetups.check(loaded(store)))
    }

    @Test fun typingANewKeyCancelsARemovalAndReplacesTheSavedOne() {
        val saved = PhotoSettings(entries = mapOf(EstimateProvider.ANTHROPIC to ProviderEntry("m", null, true, "OLD1")))
        val form = PhotoSettingsForm(saved)
        form.setRemoveKey(EstimateProvider.ANTHROPIC, true)
        form.setNewKey(EstimateProvider.ANTHROPIC, "  $claudeKey  ")
        assertFalse(form.fields(EstimateProvider.ANTHROPIC).removeKey)
        assertEquals(PhotoSettingsForm.KeyState.WillReplace(true), form.keyState(EstimateProvider.ANTHROPIC))
        assertEquals(ApiKey(claudeKey), (form.change().providers.getValue(EstimateProvider.ANTHROPIC).key as KeyChange.Replace).key)
        assertEquals("CLAU", form.preview().entry(EstimateProvider.ANTHROPIC).keyLastFour)
    }

    @Test fun noTextOfTheFormOrOfAChangeShowsAKey() {
        val form = PhotoSettingsForm(PhotoSettings())
        form.setNewKey(EstimateProvider.ANTHROPIC, Fixtures.KEY_TEXT)
        listOf(form.fields(EstimateProvider.ANTHROPIC).toString(), form.change().toString(),
            KeyRead.Present(Fixtures.KEY).toString(), Fixtures.KEY.toString()).forEach(::assertKeyAbsent)
    }

    @Test fun aFailedSaveKeepsTheEarlierSettings() {
        val store = VolatilePhotoSettingsStore()
        store.failWrites = true
        val form = PhotoSettingsForm(loaded(store))
        form.setNewKey(EstimateProvider.ANTHROPIC, claudeKey)
        assertFalse(store.save(form.change()))
        assertEquals(KeyRead.Absent, store.key(EstimateProvider.ANTHROPIC))
        assertEquals(PhotoSettings(), loaded(store))
    }

    @Test fun eachMissingPieceIsItsOwnCause() {
        fun cause(settings: PhotoSettings) = (PhotoSetups.check(settings) as PhotoSetup.NotReady).rejection
        val openAi = PhotoSettings(EstimateProvider.OPENAI, mapOf(EstimateProvider.OPENAI to ProviderEntry(null, null, true, "x")))
        assertEquals(EstimateFailure.NO_MODEL, cause(openAi).failure)
        val compatible = EstimateProvider.OPENAI_COMPATIBLE
        assertEquals(EstimateFailure.NO_BASE_URL, cause(PhotoSettings(compatible)).failure)
        assertEquals(EstimateFailure.NO_MODEL,
            cause(PhotoSettings(compatible, mapOf(compatible to ProviderEntry(null, "http://mini-pc.lan:11434/v1")))).failure)
        val ready = PhotoSetups.check(PhotoSettings(compatible, mapOf(compatible to ProviderEntry("llava", "http://mini-pc.lan:11434/v1"))))
        assertEquals(PhotoSetup.Ready(compatible, "llava", ProviderUrl("http", "mini-pc.lan", 11434, "/v1/chat/completions")), ready)
    }

    @Test fun aCompatibleServerMustBePlainHttpInTheLocalNetwork() {
        fun base(text: String) = PhotoSetups.compatibleBase(text)
        assertEquals(PhotoSetups.CompatibleBase.Valid(ProviderUrl("http", "192.168.1.50", 1234, "/v1")), base("http://192.168.1.50:1234/v1"))
        assertIs<PhotoSetups.CompatibleBase.Valid>(base("http://10.0.0.2/v1"))
        assertIs<PhotoSetups.CompatibleBase.Valid>(base("http://127.0.0.1:8080/v1"))
        assertIs<PhotoSetups.CompatibleBase.Valid>(base("HTTP://Mini-PC.lan:11434/v1/"))
        assertEquals(EstimateRejection(EstimateFailure.BASE_URL_INVALID, detail = "https_not_supported"),
            (base("https://192.168.1.50/v1") as PhotoSetups.CompatibleBase.Invalid).rejection)
        assertEquals(EstimateFailure.ADDRESS_NOT_LOCAL, (base("http://8.8.8.8/v1") as PhotoSetups.CompatibleBase.Invalid).rejection.failure)
        listOf("", "mini-pc:11434", "ftp://mini-pc/v1", "http://user:pass@mini-pc/v1", "http://mini-pc/v1?x=1",
            "http://mini-pc:0/v1", "http://mini-pc:99999/v1", "http://mini pc/v1", "http://mini-pc:/v1", "http://[::1/v1")
            .forEach { assertEquals(EstimateFailure.BASE_URL_INVALID,
                (base(it) as PhotoSetups.CompatibleBase.Invalid).rejection.failure, it) }
        assertEquals(ProviderUrl("http", "::1", 8080, "/v1"), ProviderUrl.parse("http://[::1]:8080/v1"))
        assertEquals("http://[::1]:8080/v1/chat/completions", ProviderUrl.parse("http://[::1]:8080/v1/")!!.resolve("/chat/completions").text)
    }

    @Test fun theLocalNetworkIsLoopbackPrivateLinkLocalAndUniqueLocal() {
        fun v4(vararg parts: Int) = ByteArray(4) { parts[it].toByte() }
        listOf(v4(10, 1, 2, 3), v4(127, 0, 0, 1), v4(172, 16, 0, 1), v4(172, 31, 255, 255), v4(192, 168, 0, 110),
            v4(169, 254, 1, 1)).forEach { assertTrue(LocalNetwork.isLocal(it), it.joinToString(".")) }
        listOf(v4(8, 8, 8, 8), v4(172, 15, 0, 1), v4(172, 32, 0, 1), v4(192, 169, 0, 1), v4(100, 65, 212, 74), v4(0, 0, 0, 0))
            .forEach { assertFalse(LocalNetwork.isLocal(it), it.joinToString(".")) }
        val loopback6 = ByteArray(16).also { it[15] = 1 }
        val uniqueLocal = ByteArray(16).also { it[0] = 0xfd.toByte(); it[15] = 1 }
        val linkLocal = ByteArray(16).also { it[0] = 0xfe.toByte(); it[1] = 0x80.toByte() }
        val public6 = ByteArray(16).also { it[0] = 0x20; it[1] = 0x01 }
        val mappedPrivate = ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = 192.toByte(); it[13] = 168.toByte() }
        assertTrue(LocalNetwork.isLocal(loopback6))
        assertTrue(LocalNetwork.isLocal(uniqueLocal))
        assertTrue(LocalNetwork.isLocal(linkLocal))
        assertTrue(LocalNetwork.isLocal(mappedPrivate))
        assertFalse(LocalNetwork.isLocal(public6))
        assertFalse(LocalNetwork.isLocal(ByteArray(3)))
        assertNull(PhotoSetups.ipLiteral("mini-pc.lan"))
        assertNull(PhotoSetups.ipLiteral("300.1.1.1"))
    }

    @Test fun theUseCaseSendsNothingUntilItIsReadyAndReadsTheKeyOfTheChosenProvider() {
        val store = VolatilePhotoSettingsStore()
        val transport = RecordingTransport.answering(200, Fixtures.anthropicEnvelope(Fixtures.PEN_ANSWER))
        val useCase = EstimateMealPhoto(store, transport)
        assertEquals(EstimateFailure.NO_KEY, useCase.estimate(Fixtures.PHOTO).rejection().failure)
        assertTrue(transport.requests.isEmpty())

        PhotoSettingsForm(loaded(store)).apply {
            setNewKey(EstimateProvider.ANTHROPIC, Fixtures.KEY_TEXT)
            setNewKey(EstimateProvider.OPENAI, openAiKey)
            assertTrue(store.save(change()))
        }
        assertEquals(ReferenceKind.INSULIN_PEN, useCase.estimate(Fixtures.PHOTO).accepted().reference.kind)
        val request = transport.requests.single()
        assertEquals("x-api-key" to Fixtures.KEY_TEXT, request.headers[1])
        assertEquals(ProviderEndpoints.ANTHROPIC_HOST, request.url.host)
    }

    @Test fun aCompatibleServerWithoutKeyIsAskedWithoutOne() {
        val compatible = EstimateProvider.OPENAI_COMPATIBLE
        val store = VolatilePhotoSettingsStore(PhotoSettings(compatible,
            mapOf(compatible to ProviderEntry("llava", "http://192.168.0.20:11434/v1"))))
        val transport = RecordingTransport.answering(200, Fixtures.chatEnvelope(Fixtures.NO_REFERENCE_ANSWER))
        EstimateMealPhoto(store, transport).estimate(Fixtures.PHOTO).accepted()
        assertEquals(listOf("content-type" to "application/json"), transport.requests.single().headers)
        assertEquals("http://192.168.0.20:11434/v1/chat/completions", transport.requests.single().url.text)
    }

    @Test fun unreadableSettingsOrKeysAreSaidSoAndNothingIsSent() {
        val transport = RecordingTransport.answering(200, "")
        val broken = object : PhotoSettingsStore {
            override fun read() = PhotoSettingsRead.Failed("photo.store.unreadable")
            override fun key(provider: EstimateProvider) = KeyRead.Failed("photo.store.keystore")
            override fun save(change: PhotoSettingsChange) = false
        }
        assertEquals(EstimateRejection(EstimateFailure.SETTINGS_UNREADABLE, detail = "photo.store.unreadable"),
            EstimateMealPhoto(broken, transport).estimate(Fixtures.PHOTO).rejection())
        val noKey = object : PhotoSettingsStore by broken {
            override fun read() = PhotoSettingsRead.Loaded(PhotoSettings(entries =
                mapOf(EstimateProvider.ANTHROPIC to ProviderEntry("m", null, true, "x"))))
        }
        assertEquals(EstimateRejection(EstimateFailure.SETTINGS_UNREADABLE, detail = "photo.store.keystore"),
            EstimateMealPhoto(noKey, transport).estimate(Fixtures.PHOTO).rejection())
        assertTrue(transport.requests.isEmpty())
    }

    private fun loaded(store: PhotoSettingsStore) = (store.read() as PhotoSettingsRead.Loaded).settings
}
