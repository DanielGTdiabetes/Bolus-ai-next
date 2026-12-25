package org.bolusai.scale

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR 0121: weighing a dish ingredient by ingredient, each one alone, without taking another plate for it. */
class PlateWeighingTest {
    private var now = 0L
    private val session = ScaleSession().apply { scanning(); found("PROZIS"); ready(); tared(0) }

    private fun at(ms: Long, grams: Int) {
        now += ms
        session.payload(now, byteArrayOf(6, 0, 0, 0, (grams shr 8).toByte(), grams.toByte()))
    }

    private fun added() { session.foodAdded(); session.tared(++now) }
    private fun assertGrams(grams: Int) = assertEquals<ScaleUse>(ScaleUse.Grams(grams), session.use())
    private fun assertHeld(code: String) = assertEquals<ScaleUse>(ScaleUse.Unavailable(code), session.use())

    @Test fun eachIngredientOfTheSameBowlIsWeighedAlone() {
        listOf(120, 45, 60).forEach { grams ->
            at(500, grams)
            assertGrams(grams)
            added()
            assertHeld(ScaleCodes.ZERO)
        }
    }

    @Test fun untilTheTareIsTakenTheWeightStillHoldsTheFoodBefore() {
        at(500, 120)
        session.foodAdded()
        at(500, 165)
        assertHeld(ScaleCodes.TARE_PENDING)
        session.commandRejected()
        assertHeld(ScaleCodes.TARE_PENDING)
        session.tared(++now)
        at(500, 45)
        assertGrams(45)
    }

    @Test fun theBowlLiftedAndPutBackTakesTheNextIngredient() {
        at(500, 120); added()
        at(500, -200); at(100, -420)
        assertHeld(ScaleCodes.BOWL_LIFTED)
        at(3000, -150); at(100, 2)
        assertHeld(ScaleCodes.BOWL_LIFTED)
        // The scale is silent while it rests: the next frame comes with the next ingredient.
        at(1000, 30)
        assertGrams(30)
        assertNull(session.state.hold)
    }

    @Test fun anotherPlateWithoutTaringIsRefused() {
        at(500, 120); added()
        at(500, -420)
        // The dessert passes through zero on its way up, without resting there.
        at(2000, -80); at(100, 1); at(200, 95); at(100, 180)
        assertHeld(ScaleCodes.BOWL_LIFTED)
        repeat(10) { at(1000, 180) }
        assertHeld(ScaleCodes.BOWL_LIFTED)
        session.tared(++now)
        at(500, 70)
        assertGrams(70)
    }

    @Test fun aLittleBelowZeroIsNotABowlLifted() {
        at(500, 120); added()
        at(500, -3)
        assertNull(session.state.hold)
        at(500, 40)
        assertGrams(40)
    }

    @Test fun withoutAFoodAddedOrAfterATareOfThePersonTheBowlCanBeFilledAway() {
        at(500, -300); at(2000, 150)
        assertGrams(150)
        added()
        session.tared(++now)
        at(500, -300); at(2000, 80)
        assertGrams(80)
    }

    @Test fun aNewConnectionStartsAgain() {
        at(500, 120); added(); at(500, -420)
        session.stopped(ScaleCodes.DISCONNECTED)
        session.scanning(); session.found("PROZIS"); session.ready(); session.tared(++now)
        at(500, 50)
        assertGrams(50)
    }
}
