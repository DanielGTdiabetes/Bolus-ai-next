package org.bolusai.profile

import kotlin.test.Test
import kotlin.test.assertEquals

/** ADR 0085: the maximum bolus is a whole number of rounding steps when the settings are saved. Exact, no tolerance. */
class ProfileCalculationLimitsTest {
    private fun limits(step: String?, maximum: String?): ProfileContent =
        ProfileContent(ProfileCatalog.CURRENT_SCHEMA, mgdl, madrid,
            ProfileParameter.entries.map { ParameterSchedule.allDay(it, entered("10")) })
            .withLimit(ProfileLimit.ROUND_STEP, step?.let { entered(it) } ?: ProfileValue.NotConfigured)
            .withLimit(ProfileLimit.MAX_BOLUS, maximum?.let { entered(it) } ?: ProfileValue.NotConfigured)

    private val refused = mapOf(ProfileLimit.MAX_BOLUS to ProfileFailure.MAX_BOLUS_NOT_ON_STEP)

    @Test fun aMaximumOffTheStepIsRefusedOnTheMaximumField() {
        assertEquals("profile.edit.max_bolus_not_on_step", ProfileFailure.MAX_BOLUS_NOT_ON_STEP.code)
        assertEquals(refused, CalculationLimits.problems(limits("0.5", "7.3")))
        assertEquals(refused, CalculationLimits.problems(limits("1", "7.5")))
        assertEquals(refused, CalculationLimits.problems(limits("0.05", "7.33")))
        assertEquals(refused, CalculationLimits.problems(limits("0.5", "0.3")))
    }

    @Test fun aMaximumOnTheStepIsAcceptedEvenWhereBinaryFractionsAreInexact() {
        for ((step, maximum) in listOf("0.5" to "7", "0.5" to "7.5", "0.1" to "7.3", "0.05" to "7.35", "0.3" to "6.9",
            "0.025" to "7.275", "1" to "10", "0.01" to "0.07")) {
            assertEquals(emptyMap(), CalculationLimits.problems(limits(step, maximum)), "$step / $maximum")
        }
    }

    @Test fun nothingIsCheckedUntilBothAreEnteredAndTheStepIsAboveZero() {
        assertEquals(emptyMap(), CalculationLimits.problems(limits(null, "7.3")))
        assertEquals(emptyMap(), CalculationLimits.problems(limits("0.5", null)))
        assertEquals(emptyMap(), CalculationLimits.problems(limits("0", "7.3")))
        assertEquals(emptyMap(), CalculationLimits.problems(ProfileContent.empty()))
    }

    @Test fun saveRefusesAMaximumOffTheStepAndStoresOneOnIt() {
        val repository = MemoryProfileRepository()
        val profiles = profiles(repository)
        val start = profiles.newProfile()
        assertEquals(ProfileSave.Failed(ProfileFailure.MAX_BOLUS_NOT_ON_STEP),
            profiles.save(start.with(limits("0.5", "7.3"))))
        assertEquals(0, repository.versions.size)
        val saved = profiles.saved(start.with(limits("0.5", "7")))
        assertEquals(entered("7"), saved.content.limit(ProfileLimit.MAX_BOLUS))
    }
}
