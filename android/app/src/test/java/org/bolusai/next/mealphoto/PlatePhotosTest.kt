package org.bolusai.next.mealphoto

import org.junit.Assert.assertEquals
import org.junit.Test

/** ADR 0062: the photo is reduced in memory to a technical size before it is sent; never enlarged. */
class PlatePhotosTest {
    @Test fun decodingSamplesDownWithoutGoingBelowTheSentSize() {
        assertEquals(1, PlatePhotos.sampleSize(1568, 1000))
        assertEquals(1, PlatePhotos.sampleSize(3135, 2000))
        assertEquals(2, PlatePhotos.sampleSize(3136, 2000))
        assertEquals(2, PlatePhotos.sampleSize(4000, 3000))
        assertEquals(4, PlatePhotos.sampleSize(8000, 6000))
    }

    @Test fun theLongestSideIsScaledToTheLimitKeepingTheShape() {
        assertEquals(1568 to 1176, PlatePhotos.scaled(2000, 1500))
        assertEquals(1176 to 1568, PlatePhotos.scaled(1500, 2000))
        assertEquals(800 to 600, PlatePhotos.scaled(800, 600))
        assertEquals(1568 to 1, PlatePhotos.scaled(10000, 2))
    }
}
