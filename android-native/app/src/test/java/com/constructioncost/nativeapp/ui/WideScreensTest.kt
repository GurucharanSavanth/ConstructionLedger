package com.constructioncost.nativeapp.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WideScreensTest {
    @Test fun twoPanesNeedATallScreenAndWidthForTheTextSize() {
        assertTrue(roomForTwo(760.dp, 600.dp, 1f))
        assertTrue(roomForTwo(760.dp, 600.dp, .85f))
        assertFalse(roomForTwo(759.dp, 800.dp, 1f))
        // A phone turned sideways is wide but short.
        assertFalse(roomForTwo(900.dp, 448.dp, 1f))
        // A 1280 x 800 tablet, rail taken off.
        assertTrue(roomForTwo(1058.dp, 800.dp, 1.3f))
        assertFalse(roomForTwo(1058.dp, 800.dp, 2f))
    }
}
