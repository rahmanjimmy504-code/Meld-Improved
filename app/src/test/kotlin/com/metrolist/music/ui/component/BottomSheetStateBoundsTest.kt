package com.metrolist.music.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Regression tests for the startup crash.
 *
 * [BottomSheetState.isDismissed] is read during composition to decide whether to reserve
 * space for the mini-player. The bounds it compares against come from
 * `Animatable.updateBounds`, which now runs in a `LaunchedEffect` — after composition. On
 * the very first frame the bounds were still null, and the `!!` in the derived state threw:
 *
 * ```
 * java.lang.NullPointerException: Attempt to invoke virtual method
 *   'java.lang.Class java.lang.Object.getClass()' on a null object reference
 *     at ...DerivedSnapshotState.currentRecord
 *     at ...BottomSheetState.isDismissed
 * ```
 *
 * Reported on an Amazon KFTUWI (Fire tablet) running Android 11, app version 0.9.2 (28).
 *
 * A sheet with no bounds has not been measured, so it has nothing to show: "dismissed" is
 * both the safe answer and the correct one.
 */
@RunWith(RobolectricTestRunner::class)
class BottomSheetStateBoundsTest {
    private fun stateWithoutBounds(): BottomSheetState =
        BottomSheetState(
            draggableState = DraggableState { },
            coroutineScope = CoroutineScope(Dispatchers.Unconfined),
            animatable = Animatable(0.dp, Dp.VectorConverter),
            onAnchorChanged = { },
            collapsedBound = 0.dp,
        )

    @Test
    fun `isDismissed does not throw before the bounds are set`() {
        assertTrue(
            "an unmeasured sheet must read as dismissed, not crash",
            stateWithoutBounds().isDismissed,
        )
    }

    @Test
    fun `isExpanded is false before the bounds are set`() {
        assertFalse(stateWithoutBounds().isExpanded)
    }

    @Test
    fun `progress is zero before the bounds are set`() {
        val progress = stateWithoutBounds().progress

        assertFalse("progress must never be NaN — it propagates into graphicsLayer alpha", progress.isNaN())
        assertEquals(0f, progress, 0f)
    }

    @Test
    fun `bounds fall back to zero before they are set`() {
        val state = stateWithoutBounds()

        assertEquals(0.dp, state.dismissedBound)
        assertEquals(0.dp, state.expandedBound)
    }

    @Test
    fun `isDismissed reflects the value once the bounds are known`() {
        val animatable = Animatable(0.dp, Dp.VectorConverter)
        val state =
            BottomSheetState(
                draggableState = DraggableState { },
                coroutineScope = CoroutineScope(Dispatchers.Unconfined),
                animatable = animatable,
                onAnchorChanged = { },
                collapsedBound = 80.dp,
            )

        animatable.updateBounds(0.dp, 800.dp)

        assertTrue("at the lower bound the sheet is dismissed", state.isDismissed)
        assertFalse(state.isExpanded)

        // Snap away from the lower bound. Note that raising the *lower* bound would not
        // work here: `updateBounds` clamps the current value into the new range, so the
        // value would follow the bound and still count as dismissed.
        runBlocking { animatable.snapTo(400.dp) }

        assertFalse("above the lower bound the sheet is no longer dismissed", state.isDismissed)
        assertFalse(state.isExpanded)
        assertEquals(400.dp, state.value)
    }
}
