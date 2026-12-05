package org.bolusai.mealphoto

/**
 * The settings form of the photo estimate (ADR 0062, ADR 0034): tap a value, change it, one «Guardar». Each provider
 * keeps its own model, base address and key text while the user moves between them, so choosing another provider
 * never clears or mixes values. Pure: the screen draws it and the store saves [change].
 *
 * A saved key is never put back in a field: the form only knows that one is saved and its last four characters. A
 * new key typed here replaces it on save; [removeKey] deletes it on save.
 */
class PhotoSettingsForm(private val saved: PhotoSettings) {
    class ProviderFields(var model: String, var baseUrl: String, var newKey: String, var removeKey: Boolean) {
        override fun toString(): String = "ProviderFields(model=$model, baseUrl=$baseUrl, newKey=redacted, removeKey=$removeKey)"
    }

    var selected: EstimateProvider = saved.selected
        private set

    private val fields: Map<EstimateProvider, ProviderFields> = EstimateProvider.entries.associateWith { provider ->
        val entry = saved.entry(provider)
        ProviderFields(entry.model ?: PhotoSettings.initialModel(provider), entry.baseUrl.orEmpty(), "", false)
    }

    fun fields(provider: EstimateProvider): ProviderFields = fields.getValue(provider)

    fun select(provider: EstimateProvider) { selected = provider }

    fun setModel(provider: EstimateProvider, text: String) { fields(provider).model = text }

    fun setBaseUrl(provider: EstimateProvider, text: String) { fields(provider).baseUrl = text }

    /** Typing a new key cancels a pending removal: the new key is what «Guardar» keeps. */
    fun setNewKey(provider: EstimateProvider, text: String) {
        fields(provider).newKey = text
        if (text.isNotBlank()) fields(provider).removeKey = false
    }

    fun setRemoveKey(provider: EstimateProvider, remove: Boolean) {
        fields(provider).removeKey = remove
        if (remove) fields(provider).newKey = ""
    }

    /** What the key line says now: saved with its last four characters, about to change, or none. */
    fun keyState(provider: EstimateProvider): KeyState {
        val entry = saved.entry(provider)
        val values = fields(provider)
        return when {
            values.newKey.isNotBlank() -> KeyState.WillReplace(entry.hasKey)
            values.removeKey && entry.hasKey -> KeyState.WillRemove
            entry.hasKey -> KeyState.Saved(entry.keyLastFour)
            else -> KeyState.None
        }
    }

    sealed interface KeyState {
        data class Saved(val lastFour: String?) : KeyState
        data class WillReplace(val replacesSaved: Boolean) : KeyState
        data object WillRemove : KeyState
        data object None : KeyState
    }

    /** The settings the form would save, for the readiness line of the form before saving. */
    fun preview(): PhotoSettings = PhotoSettings(selected, EstimateProvider.entries.associateWith { provider ->
        val entry = saved.entry(provider)
        val values = fields(provider)
        val hasKey = values.newKey.isNotBlank() || (entry.hasKey && !values.removeKey)
        ProviderEntry(clean(values.model), clean(values.baseUrl), hasKey,
            if (values.newKey.isNotBlank()) values.newKey.trim().takeLast(4) else entry.keyLastFour.takeIf { hasKey })
    })

    val dirty: Boolean get() = change().let { change ->
        change.selected != saved.selected || change.providers.any { (provider, values) ->
            val entry = saved.entry(provider)
            values.key != KeyChange.Keep || values.model != entry.model || values.baseUrl != entry.baseUrl
        }
    }

    fun change(): PhotoSettingsChange = PhotoSettingsChange(selected, EstimateProvider.entries.associateWith { provider ->
        val values = fields(provider)
        val entry = saved.entry(provider)
        val key = when {
            values.newKey.isNotBlank() -> KeyChange.Replace(ApiKey(values.newKey.trim()))
            values.removeKey && entry.hasKey -> KeyChange.Remove
            else -> KeyChange.Keep
        }
        // The starting text of a model field is saved only together with something the user did save for it.
        val untouchedInitial = entry.model == null && values.model == PhotoSettings.initialModel(provider) &&
            key == KeyChange.Keep && clean(values.baseUrl) == entry.baseUrl && !entry.hasKey
        ProviderChange(if (untouchedInitial) null else clean(values.model), clean(values.baseUrl), key)
    })

    private fun clean(text: String): String? = text.trim().takeIf { it.isNotEmpty() }
}
