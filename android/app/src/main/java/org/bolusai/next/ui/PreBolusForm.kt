package org.bolusai.next.ui

import org.bolusai.profile.PreBolusFormStart
import org.bolusai.profile.ProfileContent

/** Pure rule of the waits of «Espera antes de comer» (ADR 0129), apart from the profile model so it runs on the JVM. */
internal object PreBolusForm {
    /** Texts to type when the user asks for the starting waits; a stored or typed value always wins. */
    fun startingTexts(content: ProfileContent, input: (String) -> String): Map<String, String> =
        PreBolusFormStart.proposals(content).entries
            .map { (limit, value) -> ProfileFieldKeys.limitKey(limit) to value.text }
            .filter { (key, _) -> input(key).isBlank() }
            .toMap()
}
