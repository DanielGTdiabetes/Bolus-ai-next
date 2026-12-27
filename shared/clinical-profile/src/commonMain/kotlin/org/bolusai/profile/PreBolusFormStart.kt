package org.bolusai.profile

/**
 * Starting values the settings form proposes for the wait before eating with each rapid insulin (owner decision of
 * 2026-12-27, ADR 0129), typed only when the person asks for them. Form text only: storage, codec, fingerprint and every
 * reader never use them, and they become profile data only when the user saves. From `DanielGTdiabetes/bolus_ai` `main`
 * `e48c4ab896751091f323379b17c6211aff793487`, `frontend/src/pages/SettingsPage.jsx`: 5 min with Fiasp, 15 min otherwise.
 */
object PreBolusFormStart {
    const val LEGACY_SHA = "e48c4ab896751091f323379b17c6211aff793487"

    val VALUES: Map<ProfileLimit, CanonicalDecimal> = mapOf(ProfileLimit.PRE_BOLUS_WAIT to CanonicalDecimal("5"),
        ProfileLimit.PRE_BOLUS_WAIT_NOVORAPID to CanonicalDecimal("15"))

    /** The proposal for the fields of [content] that hold no entered value; a stored or typed value always wins. */
    fun proposals(content: ProfileContent): Map<ProfileLimit, CanonicalDecimal> =
        VALUES.filterKeys { content.limit(it) !is ProfileValue.Entered }
}
