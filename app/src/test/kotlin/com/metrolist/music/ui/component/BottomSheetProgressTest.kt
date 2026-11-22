package com.metrolist.music.ui.component

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the split-screen freeze.
 *
 * When the window is shorter than the player's chrome (status/nav insets + nav bar +
 * mini-player), the bottom sheet's expanded and collapsed bounds coincide. The progress
 * ratio divided by zero, produced NaN, and NaN sailed through `coerceIn` into
 * `graphicsLayer { alpha = ... }`. The player then stopped responding to touch until the
 * window was resized. These tests pin the degenerate cases.
 */
@RunWith(RobolectricTestRunner::class)
class BottomSheetProgressTest {
    @Test
    fun `collapsed sheet reports zero progress`() {
        assertEquals(
            0f,
            sheetProgress(value = 80.dp, collapsedBound = 80.dp, expandedBound = 800.dp),
            0f,
        )
    }

    @Test
    fun `expanded sheet reports full progress`() {
        assertEquals(
            1f,
            sheetProgress(value = 800.dp, collapsedBound = 80.dp, expandedBound = 800.dp),
            0f,
        )
    }

    @Test
    fun `halfway reports one half`() {
        assertEquals(
            0.5f,
            sheetProgress(value = 440.dp, collapsedBound = 80.dp, expandedBound = 800.dp),
            0.0001f,
        )
    }

    @Test
    fun `no room to expand is zero and never NaN`() {
        // The window is shorter than the chrome: collapsed and expanded are identical.
        val progress = sheetProgress(value = 200.dp, collapsedBound = 200.dp, expandedBound = 200.dp)

        assertFalse("progress must never be NaN — it propagates into graphicsLayer alpha", progress.isNaN())
        assertEquals(0f, progress, 0f)
    }

    @Test
    fun `collapsed above expanded is zero and never NaN`() {
        // Also reachable: the clamp in MainActivity can invert the two bounds for one frame
        // while the window is being resized.
        val progress = sheetProgress(value = 300.dp, collapsedBound = 400.dp, expandedBound = 200.dp)

        assertFalse(progress.isNaN())
        assertEquals(0f, progress, 0f)
    }

    @Test
    fun `progress is clamped when the value escapes the bounds`() {
        // Animatable clamps on assignment, but a resize can leave `value` momentarily
        // outside the new bounds; the result must stay usable as an alpha multiplier.
        val below = sheetProgress(value = 0.dp, collapsedBound = 80.dp, expandedBound = 800.dp)
        val above = sheetProgress(value = 2000.dp, collapsedBound = 80.dp, expandedBound = 800.dp)

        assertTrue("below-collapsed progress must stay in range: $below", below in 0f..1f)
        assertTrue("above-expanded progress must stay in range: $above", above in 0f..1f)
    }
}
