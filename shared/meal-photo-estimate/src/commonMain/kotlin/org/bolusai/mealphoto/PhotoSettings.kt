package org.bolusai.mealphoto

/**
 * Settings of the photo estimate (ADR 0062), a plain form as every editable screen of Next (ADR 0034): the chosen
 * provider and, separately for each provider, its model, its key and (compatible only) its base address. Changing
 * the chosen provider never clears or mixes another provider's values.
 *
 * Keys come only from this form: never from files, build variables or a sign-in. The store keeps them encrypted
 * (Android Keystore on the phone); this model only knows whether one is saved and its last four characters.
 */
data class ProviderEntry(
    val model: String? = null,
    val baseUrl: String? = null,
    val hasKey: Boolean = false,
    val keyLastFour: String? = null,
)

data class PhotoSettings(
    val selected: EstimateProvider = DEFAULT_PROVIDER,
    val entries: Map<EstimateProvider, ProviderEntry> = emptyMap(),
) {
    fun entry(provider: EstimateProvider): ProviderEntry = entries[provider] ?: ProviderEntry()

    companion object {
        /** Owner's decision of 2026-12-05: Claude is the provider chosen until the user picks another. */
        val DEFAULT_PROVIDER = EstimateProvider.ANTHROPIC

        /**
         * Text the model field shows before anything is saved. Only Anthropic has one (owner, 2026-12-05); it is an
         * editable starting text, a technical constant, and is stored only when the user saves the form.
         */
        fun initialModel(provider: EstimateProvider): String = when (provider) {
            EstimateProvider.ANTHROPIC -> AnthropicEstimator.SUGGESTED_MODEL
            EstimateProvider.OPENAI, EstimateProvider.OPENAI_COMPATIBLE -> ""
        }
    }
}

sealed interface KeyChange {
    data object Keep : KeyChange
    class Replace(val key: ApiKey) : KeyChange {
        override fun toString(): String = "Replace(redacted)"
    }
    data object Remove : KeyChange
}

data class ProviderChange(val model: String?, val baseUrl: String?, val key: KeyChange)

/** What one «Guardar» writes: the chosen provider and every provider's values, all at once. */
data class PhotoSettingsChange(val selected: EstimateProvider, val providers: Map<EstimateProvider, ProviderChange>)

sealed interface PhotoSettingsRead {
    data class Loaded(val settings: PhotoSettings) : PhotoSettingsRead
    data class Failed(val code: String) : PhotoSettingsRead
}

sealed interface KeyRead {
    class Present(val key: ApiKey) : KeyRead {
        override fun toString(): String = "Present(redacted)"
    }
    data object Absent : KeyRead
    data class Failed(val code: String) : KeyRead
}

/** Where the settings live. The phone's store encrypts keys with the Android Keystore; an iOS one would use the Keychain. */
interface PhotoSettingsStore {
    fun read(): PhotoSettingsRead
    fun key(provider: EstimateProvider): KeyRead

    /** All or nothing: returns false when the change could not be stored, and the earlier settings stay. */
    fun save(change: PhotoSettingsChange): Boolean
}

/** Settings that forget: tests, and instrumentation, which must never touch the installed app's keys. */
class VolatilePhotoSettingsStore(initial: PhotoSettings = PhotoSettings()) : PhotoSettingsStore {
    private var settings = initial
    private val keys = mutableMapOf<EstimateProvider, ApiKey>()
    var failWrites = false

    override fun read(): PhotoSettingsRead = PhotoSettingsRead.Loaded(settings)

    override fun key(provider: EstimateProvider): KeyRead = keys[provider]?.let(KeyRead::Present) ?: KeyRead.Absent

    override fun save(change: PhotoSettingsChange): Boolean {
        if (failWrites) return false
        val entries = settings.entries.toMutableMap()
        change.providers.forEach { (provider, values) ->
            when (val key = values.key) {
                KeyChange.Keep -> Unit
                is KeyChange.Replace -> keys[provider] = key.key
                KeyChange.Remove -> keys.remove(provider)
            }
            val stored = keys[provider]
            entries[provider] = ProviderEntry(values.model, values.baseUrl, stored != null, stored?.lastFour)
        }
        settings = PhotoSettings(change.selected, entries)
        return true
    }
}

/** Whether the chosen provider can be asked, and if not, the first real cause, as the screen must say it. */
sealed interface PhotoSetup {
    val provider: EstimateProvider

    data class Ready(override val provider: EstimateProvider, val model: String, val endpoint: ProviderUrl) : PhotoSetup
    data class NotReady(override val provider: EstimateProvider, val rejection: EstimateRejection) : PhotoSetup
}

object PhotoSetups {
    fun check(settings: PhotoSettings): PhotoSetup {
        val provider = settings.selected
        val entry = settings.entry(provider)
        fun missing(failure: EstimateFailure, detail: String? = null) =
            PhotoSetup.NotReady(provider, EstimateRejection(failure, detail = detail))
        val endpoint = when (provider) {
            EstimateProvider.ANTHROPIC -> ProviderEndpoints.ANTHROPIC_MESSAGES
            EstimateProvider.OPENAI -> ProviderEndpoints.OPENAI_CHAT
            EstimateProvider.OPENAI_COMPATIBLE -> {
                val text = entry.baseUrl?.takeIf { it.isNotBlank() } ?: return missing(EstimateFailure.NO_BASE_URL)
                when (val base = compatibleBase(text)) {
                    is CompatibleBase.Valid -> base.url.resolve("/chat/completions")
                    is CompatibleBase.Invalid -> return PhotoSetup.NotReady(provider, base.rejection)
                }
            }
        }
        // A compatible server on the local network may not need a key; the cloud providers always do.
        if (provider != EstimateProvider.OPENAI_COMPATIBLE && !entry.hasKey) return missing(EstimateFailure.NO_KEY)
        val model = entry.model?.trim()?.takeIf { it.isNotEmpty() } ?: return missing(EstimateFailure.NO_MODEL)
        return PhotoSetup.Ready(provider, model, endpoint)
    }

    sealed interface CompatibleBase {
        data class Valid(val url: ProviderUrl) : CompatibleBase
        data class Invalid(val rejection: EstimateRejection) : CompatibleBase
    }

    /**
     * The base address of a compatible server: plain `http` to the local network only (ADR 0062). An address written
     * as a number must be local here; a name is resolved and checked by the platform before it connects. HTTPS is not
     * offered: the app trusts no certificate authority for any host but the fixed ones.
     */
    fun compatibleBase(text: String): CompatibleBase {
        val url = ProviderUrl.parse(text)
            ?: return CompatibleBase.Invalid(EstimateRejection(EstimateFailure.BASE_URL_INVALID, detail = "form"))
        if (url.scheme != "http") {
            return CompatibleBase.Invalid(EstimateRejection(EstimateFailure.BASE_URL_INVALID, detail = "https_not_supported"))
        }
        val literal = ipLiteral(url.host)
        if (literal != null && !LocalNetwork.isLocal(literal)) {
            return CompatibleBase.Invalid(EstimateRejection(EstimateFailure.ADDRESS_NOT_LOCAL))
        }
        return CompatibleBase.Valid(url)
    }

    /** The bytes of an IPv4 dotted literal, or `null` for anything else (a name, or IPv6, left to the platform). */
    fun ipLiteral(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) }) return null
        val values = parts.map { it.toInt() }
        if (values.any { it > 255 }) return null
        return ByteArray(4) { values[it].toByte() }
    }

    /** The estimator of a ready setup. [key] is required for the cloud providers and optional for a compatible server. */
    fun estimator(setup: PhotoSetup.Ready, key: ApiKey?, transport: PhotoTransport): MealPhotoEstimator =
        when (setup.provider) {
            EstimateProvider.ANTHROPIC -> AnthropicEstimator(requireNotNull(key) { "photo.config.no_key" }, setup.model, transport)
            EstimateProvider.OPENAI -> ChatCompletionsEstimator(EstimateProvider.OPENAI, setup.endpoint,
                requireNotNull(key) { "photo.config.no_key" }, setup.model, transport)
            EstimateProvider.OPENAI_COMPATIBLE ->
                ChatCompletionsEstimator(EstimateProvider.OPENAI_COMPATIBLE, setup.endpoint, key, setup.model, transport)
        }
}

/**
 * The use case of the Escanear screen: reads the settings and the key at the moment of sending, asks the chosen
 * provider once and returns what happened. It keeps nothing: neither the photo nor the key outlives the call.
 */
class EstimateMealPhoto(private val store: PhotoSettingsStore, private val transport: PhotoTransport) {
    fun setup(): PhotoSetup = when (val read = store.read()) {
        is PhotoSettingsRead.Loaded -> PhotoSetups.check(read.settings)
        is PhotoSettingsRead.Failed -> PhotoSetup.NotReady(PhotoSettings.DEFAULT_PROVIDER,
            EstimateRejection(EstimateFailure.SETTINGS_UNREADABLE, detail = read.code.takeIf(::isCode)))
    }

    fun estimate(photo: PlatePhoto): EstimateResult {
        val setup = when (val checked = setup()) {
            is PhotoSetup.NotReady -> return EstimateResult.Rejected(checked.rejection)
            is PhotoSetup.Ready -> checked
        }
        val key = when (val read = store.key(setup.provider)) {
            is KeyRead.Present -> read.key
            KeyRead.Absent -> if (setup.provider == EstimateProvider.OPENAI_COMPATIBLE) null
                else return EstimateResult.Rejected(EstimateRejection(EstimateFailure.NO_KEY))
            is KeyRead.Failed -> return EstimateResult.Rejected(
                EstimateRejection(EstimateFailure.SETTINGS_UNREADABLE, detail = read.code.takeIf(::isCode)))
        }
        return PhotoSetups.estimator(setup, key, transport).estimate(photo)
    }
}
