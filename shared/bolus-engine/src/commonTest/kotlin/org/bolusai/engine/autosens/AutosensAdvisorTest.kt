package org.bolusai.engine.autosens

import org.bolusai.engine.candidate.Input
import kotlin.test.Test
import kotlin.test.assertEquals

class AutosensAdvisorTest {
    @Test
    fun reproducesEveryLegacyVector() {
        assertEquals(AutosensAdvisorRules.LEGACY_SHA, AUTOSENS_ADVISOR_VECTORS_SHA)
        assertEquals(16, AUTOSENS_ADVISOR_VECTORS.size)
        for (v in AUTOSENS_ADVISOR_VECTORS) {
            val label = "${v.ratio} ${v.currentIsf}"
            val advice = AutosensAdvisor.evaluate(localResult(localComputed(v.ratio, v.localReason)), Input.Provided(v.currentIsf))
            if (v.direction == null) {
                assertEquals(AutosensAdvice.NoSuggestion::class, advice::class, label)
                continue
            }
            val s = advice as? AutosensAdvice.Suggestion ?: error("$label: $advice")
            assertEquals(v.direction, s.direction.code, label)
            assertEquals(v.currentIsf, s.currentIsf, label)
            assertEquals(v.suggestedIsf, s.suggestedIsf, label)
            assertEquals(v.ratio, s.ratio, label)
            assertEquals(v.reason, s.reason, label)
        }
    }

    @Test
    fun noSuggestionSaysWhich() {
        assertEquals(AutosensAdvice.NoSuggestion(AutosensAdvisorRules.NO_SUGGESTION_WITHIN_NOISE),
            AutosensAdvisor.evaluate(localResult(localComputed(1.05)), Input.Provided(50.0)))
        assertEquals(AutosensAdvice.NoSuggestion(AutosensAdvisorRules.NO_SUGGESTION_CHANGE_TOO_SMALL),
            AutosensAdvisor.evaluate(localResult(localComputed(1.06)), Input.Provided(5.0)))
    }

    @Test
    fun absentInputsAreCausesNotLegacyDefaults() {
        // Legacy `getattr(us.cf, slot, 30.0)` is not ported: an absent ISF is a cause.
        assertEquals(AutosensAdvice.Unavailable(listOf("profile.sensitivity.not_configured")),
            AutosensAdvisor.evaluate(localResult(localComputed(1.2)), Input.Unavailable("profile.sensitivity.not_configured")))
        assertEquals(AutosensAdvice.Unavailable(listOf(AutosensAdvisorRules.ISF_NOT_POSITIVE)),
            AutosensAdvisor.evaluate(localResult(localComputed(1.2)), Input.Provided(0.0)))
        assertEquals(AutosensAdvice.Unavailable(listOf(AutosensAdvisorRules.ISF_NOT_POSITIVE)),
            AutosensAdvisor.evaluate(localResult(localComputed(1.2)), Input.Provided(Double.NaN)))
        assertEquals(AutosensAdvice.Unavailable(listOf("glucose.log.unreadable")),
            AutosensAdvisor.evaluate(localResult(LocalAutosensOutcome.Unavailable(listOf("glucose.log.unreadable"))),
                Input.Provided(50.0)))
        // Inside the noise band Legacy does not read the ISF, so an absent one does not matter.
        assertEquals(AutosensAdvice.NoSuggestion(AutosensAdvisorRules.NO_SUGGESTION_WITHIN_NOISE),
            AutosensAdvisor.evaluate(localResult(localComputed(1.0)), Input.Unavailable("profile.sensitivity.not_configured")))
    }
}
