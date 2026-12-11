package com.mogs.scanner.core.imaging

import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM tests for the import decode-size decision (T-07a). */
class NormalizeReductionTest {

    @Test
    fun smallImagesDecodeAtFullSize() {
        assertEquals(1, NormalizeEngine.reducedFlagFor(4000, 3000))
    }

    @Test
    fun largeJpegsStepDownBeforeDecode() {
        assertEquals(2, NormalizeEngine.reducedFlagFor(7000, 4000))
        assertEquals(4, NormalizeEngine.reducedFlagFor(12000, 9000))
        assertEquals(8, NormalizeEngine.reducedFlagFor(40000, 30000))
    }

    @Test
    fun capsAreBasedOnTotalPixelsNotOneSide() {
        assertEquals(1, NormalizeEngine.reducedFlagFor(8000, 2500))
        assertEquals(2, NormalizeEngine.reducedFlagFor(8000, 4000))
    }
}
