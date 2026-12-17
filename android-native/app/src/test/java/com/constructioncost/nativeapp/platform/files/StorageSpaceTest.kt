package com.constructioncost.nativeapp.platform.files

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageSpaceTest {
    @Test fun spaceUsedSinceTheStartComesOutOfTheBudget() {
        // 5,000 allowed of 8,000 free. After 1,000 is written, 4,000 is left although 7,000 is still free.
        assertEquals(5_000L, remainingPrivateBytes(budget = 5_000, freeAtStart = 8_000, freeNow = 8_000))
        assertEquals(4_000L, remainingPrivateBytes(budget = 5_000, freeAtStart = 8_000, freeNow = 7_000))
    }

    @Test fun neverReportsMoreThanIsFreeNow() {
        // Space freed between the two first readings can leave the budget above the starting free space.
        assertEquals(3_000L, remainingPrivateBytes(budget = 9_000, freeAtStart = 8_000, freeNow = 3_000))
    }

    @Test fun spaceFreedDuringTheReadDoesNotRaiseTheBudget() {
        assertEquals(5_000L, remainingPrivateBytes(budget = 5_000, freeAtStart = 8_000, freeNow = 20_000))
    }

    @Test fun usingMoreThanTheBudgetLeavesNothing() {
        assertEquals(-1_000L, remainingPrivateBytes(budget = 5_000, freeAtStart = 8_000, freeNow = 2_000))
    }
}
