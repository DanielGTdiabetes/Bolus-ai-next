package org.bolusai.profile

/**
 * The amounts of the automatic dual bolus of content schema 10 (ADR 0089): the grams of fat and of protein of a meal
 * from which Bolo preselects the dual bolus. Declared by the user; every reader is pure and adds no default. A version
 * of an earlier schema reads `profile.<code>.not_in_schema` and an empty field `profile.<code>.not_configured`; while an
 * amount is not configured, that nutrient never preselects anything.
 */
object DualAutoSettings {
    val FIELDS: List<ProfileLimit> = ProfileLimit.of(ProfileFieldGroup.DUAL_AUTO)

    /** Grams of fat of the meal from which the dual bolus is preselected. */
    fun fatGrams(content: ProfileContent): SettingRead<CanonicalDecimal> = decimal(content, ProfileLimit.DUAL_AUTO_FAT)

    /** Grams of protein of the meal from which the dual bolus is preselected. */
    fun proteinGrams(content: ProfileContent): SettingRead<CanonicalDecimal> = decimal(content, ProfileLimit.DUAL_AUTO_PROTEIN)

    /**
     * Why these amounts cannot be saved as they are, per field; empty when they can. Structure only, no clinical range:
     * an entered amount is above `0` (the storage already refuses a negative one). An empty amount is legitimate: that
     * nutrient never preselects the dual bolus.
     */
    fun problems(content: ProfileContent): Map<ProfileLimit, ProfileFailure> = buildMap {
        FIELDS.forEach { limit ->
            val value = content.limit(limit) as? ProfileValue.Entered ?: return@forEach
            if (value.decimal.text == "0") put(limit, ProfileFailure.DUAL_AUTO_NOT_POSITIVE)
        }
    }

    private fun decimal(content: ProfileContent, limit: ProfileLimit): SettingRead<CanonicalDecimal> =
        when (val value = content.limit(limit)) {
            null -> SettingRead.Unavailable("profile.${limit.code}.not_in_schema")
            ProfileValue.NotConfigured -> SettingRead.Unavailable("profile.${limit.code}.not_configured")
            is ProfileValue.Entered -> SettingRead.Provided(value.decimal)
        }
}

/**
 * Starting values the settings form proposes for the automatic dual bolus (owner decision of 2026-12-06, ADR 0089: «Sí,
 * pero voy a subir los valores para que se activen a valores más altos»), as the Autosens ones of ADR 0072. They are
 * form text only: storage, codec, fingerprint and every reader never use them, and they become profile data only when
 * the user saves them. From `DanielGTdiabetes/bolus_ai` `main` `e48c4ab896751091f323379b17c6211aff793487`,
 * `frontend/src/pages/BolusPage.jsx` line 261: `(macroHints.fat || 0) >= 15 || (macroHints.protein || 0) >= 20`.
 */
object DualAutoFormStart {
    const val LEGACY_SHA = "e48c4ab896751091f323379b17c6211aff793487"

    /** `frontend/src/pages/BolusPage.jsx:261`, `hasMacroTrigger`: `(macroHints.fat || 0) >= 15`. */
    val FAT_GRAMS = CanonicalDecimal("15")

    /** `frontend/src/pages/BolusPage.jsx:261`, `hasMacroTrigger`: `(macroHints.protein || 0) >= 20`. */
    val PROTEIN_GRAMS = CanonicalDecimal("20")

    val VALUES: Map<ProfileLimit, CanonicalDecimal> = mapOf(
        ProfileLimit.DUAL_AUTO_FAT to FAT_GRAMS,
        ProfileLimit.DUAL_AUTO_PROTEIN to PROTEIN_GRAMS,
    )

    /** The proposal for the fields of [content] that hold no entered value; a stored or typed value always wins. */
    fun proposals(content: ProfileContent): Map<ProfileLimit, CanonicalDecimal> =
        VALUES.filterKeys { content.limit(it) !is ProfileValue.Entered }
}
