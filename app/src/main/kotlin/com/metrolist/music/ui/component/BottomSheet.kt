/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import com.metrolist.music.constants.NavigationBarAnimationSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.pow
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.dp

/**
 * Bottom Sheet
 * Modified from [ViMusic](https://github.com/vfsfitvnm/ViMusic)
 */
@Composable
fun BottomSheet(
    state: BottomSheetState,
    modifier: Modifier = Modifier,
    background: @Composable (BoxScope.() -> Unit) = { },
    onDismiss: (() -> Unit)? = null,
    collapsedContent: @Composable BoxScope.() -> Unit,
    isExpandable: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    
    Box(
        modifier = modifier
            .graphicsLayer {
                // background fades during about 10%-61% progress
                alpha = (1.4f * (state.progress.coerceAtLeast(0.1f) - 0.1f).pow(0.5f)).coerceIn(0f, 1f)
            }
            .fillMaxSize(),
        content = background
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            // Use graphicsLayer for offset to ensure hardware acceleration and 120Hz support
            .graphicsLayer {
                val y = (state.expandedBound - state.value)
                    .toPx()
                    .coerceAtLeast(0f)
                translationY = y
            }
            .pointerInput(state, isExpandable) {
                if (!isExpandable) return@pointerInput
                val velocityTracker = VelocityTracker()

                detectVerticalDragGestures(
                    onVerticalDrag = { change, dragAmount ->
                        velocityTracker.addPointerInputChange(change)
                        state.dispatchRawDelta(dragAmount)
                    },
                    onDragCancel = {
                        velocityTracker.resetTracking()
                        state.snapTo(state.collapsedBound)
                    },
                    onDragEnd = {
                        val velocity = -velocityTracker.calculateVelocity().y
                        velocityTracker.resetTracking()
                        state.performFling(velocity, onDismiss)
                    }
                )
            }
            .graphicsLayer {
                val cornerRadius = if (!state.isExpanded) 16.dp.toPx() else 0f
                shape = RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
                clip = true
            }
    ) {
        if (!state.isCollapsed && !state.isDismissed) {
            PredictiveBackHandler { progress ->
                val initialValue = state.value
                try {
                    val range = initialValue - state.collapsedBound
                    progress.collect { event ->
                        state.snapToAndWait(
                            initialValue - range * event.progress.coerceIn(0f, 1f)
                        )
                    }
                    state.collapseSoft()
                } catch (_: CancellationException) {
                    state.expandSoft()
                }
            }
        }

        // main content
        if (!state.isCollapsed) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = ((state.progress - 0.15f) * 4).coerceIn(0f, 1f)
                    },
                content = content
            )
        }

        if (!state.isExpanded && (onDismiss == null || !state.isDismissed)) {
            Box(
                modifier =
                Modifier
                    .graphicsLayer {
                        alpha = 1f - (state.progress * 4).coerceAtMost(1f)
                    }.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { if (isExpandable) state.expandSoft() },
                    )
                    .focusable(false)
                    .fillMaxWidth()
                    .height(state.collapsedBound),
                content = collapsedContent,
            )
        }
    }
}

@Stable
class BottomSheetState(
    draggableState: DraggableState,
    private val coroutineScope: CoroutineScope,
    private val animatable: Animatable<Dp, AnimationVector1D>,
    private val onAnchorChanged: (Int) -> Unit,
    collapsedBound: Dp,
) : DraggableState by draggableState {
    /**
     * The collapsed anchor. Reassignable because it is derived from window height, which
     * changes when the window is resized; `val` here made `remember` recreate the whole
     * state object instead.
     */
    var collapsedBound: Dp = collapsedBound
        private set

    /** Called by [rememberBottomSheetState] when the window resized. */
    internal fun updateCollapsedBound(value: Dp) {
        collapsedBound = value
    }

    // `Animatable.lowerBound` / `upperBound` are null until `updateBounds` runs, which now
    // happens in a `LaunchedEffect` rather than during composition (see
    // [rememberBottomSheetState]). Composition reads [isDismissed] on the very first frame,
    // before any effect is dispatched, so `!!` here crashed with a NullPointerException
    // inside `DerivedSnapshotState.currentRecord` — the `getClass()` call on the null
    // snapshot object. Reading "no bounds yet" as "dismissed" is also the correct
    // behaviour: an unmeasured sheet has nothing to show.
    internal val dismissedBoundOrNull: Dp?
        get() = animatable.lowerBound

    internal val expandedBoundOrNull: Dp?
        get() = animatable.upperBound

    val dismissedBound: Dp
        get() = dismissedBoundOrNull ?: 0.dp

    val expandedBound: Dp
        get() = expandedBoundOrNull ?: 0.dp

    val value by animatable.asState()

    val isDismissed by derivedStateOf {
        val lower = animatable.lowerBound ?: return@derivedStateOf true
        value == lower
    }

    val isCollapsed by derivedStateOf {
        value == collapsedBound
    }

    val isExpanded by derivedStateOf {
        val upper = animatable.upperBound ?: return@derivedStateOf false
        value == upper
    }

    /**
     * 0 when collapsed, 1 when expanded.
     *
     * The range is `expandedBound - collapsedBound`, which is zero whenever the sheet has
     * no room to expand — a freeform window or a 50/50 split shorter than the chrome
     * (insets + nav bar + mini-player). A raw division then returned NaN, and NaN is
     * poison here: `coerceIn` does not clamp it, so `alpha = (progress - 0.15f) * 4` stayed
     * NaN, `graphicsLayer { alpha = NaN }` made the player's layer/render node invalid, and
     * Compose kept re-running every dependent draw. The result is a window that ignores all
     * input until it is resized again. Degrade to "collapsed" instead.
     */
    val progress by derivedStateOf {
        // No bounds yet -> nothing has been laid out -> report "collapsed" rather than
        // crashing or emitting NaN.
        val upper = animatable.upperBound ?: return@derivedStateOf 0f
        sheetProgress(
            value = animatable.value,
            collapsedBound = collapsedBound,
            expandedBound = upper,
        )
    }

    fun collapse(animationSpec: AnimationSpec<Dp>) {
        onAnchorChanged(collapsedAnchor)
        coroutineScope.launch {
            animatable.animateTo(collapsedBound, animationSpec)
        }
    }

    fun expand(animationSpec: AnimationSpec<Dp>) {
        // Before the first measure there is no upper bound to expand to; the pending
        // LaunchedEffect will settle on the remembered anchor once the bounds exist.
        val target = animatable.upperBound ?: return
        onAnchorChanged(expandedAnchor)
        coroutineScope.launch {
            animatable.animateTo(target, animationSpec)
        }
    }

    private fun collapse() {
        collapse(SpringSpec())
    }

    private fun expand() {
        expand(SpringSpec())
    }

    fun collapseSoft() {
        collapse(spring(stiffness = Spring.StiffnessMediumLow))
    }

    fun expandSoft() {
        expand(spring(stiffness = Spring.StiffnessMediumLow))
    }

    fun dismiss() {
        val target = animatable.lowerBound ?: return
        onAnchorChanged(dismissedAnchor)
        coroutineScope.launch {
            animatable.animateTo(target)
        }
    }
    
    fun snapTo(value: Dp) {
        coroutineScope.launch {
            animatable.snapTo(value)
        }
    }

    suspend fun snapToAndWait(value: Dp) {
        animatable.snapTo(value)
    }

    fun performFling(velocity: Float, onDismiss: (() -> Unit)?) {
        if (velocity > 250) {
            expand()
        } else if (velocity < -250) {
            if (value < collapsedBound && onDismiss != null) {
                dismiss()
                onDismiss.invoke()
            } else {
                collapse()
            }
        } else {
            val l0 = dismissedBound
            val l1 = (collapsedBound - dismissedBound) / 2
            val l2 = (expandedBound - collapsedBound) / 2
            val l3 = expandedBound

            when (value) {
                in l0..l1 -> {
                    if (onDismiss != null) {
                        dismiss()
                        onDismiss.invoke()
                    } else {
                        collapse()
                    }
                }

                in l1..l2 -> collapse()
                in l2..l3 -> expand()
                else -> Unit
            }
        }
    }

    val preUpPostDownNestedScrollConnection
        get() = object : NestedScrollConnection {
            var isTopReached = false

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isExpanded && available.y < 0) {
                    isTopReached = false
                }

                return if (isTopReached && available.y < 0 && source == NestedScrollSource.UserInput) {
                    dispatchRawDelta(available.y)
                    available
                } else {
                    Offset.Zero
                }
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!isTopReached) {
                    isTopReached = consumed.y == 0f && available.y > 0
                }

                return if (isTopReached && source == NestedScrollSource.UserInput) {
                    dispatchRawDelta(available.y)
                    available
                } else {
                    Offset.Zero
                }
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                return if (isTopReached) {
                    val velocity = -available.y
                    performFling(velocity, null)

                    available
                } else {
                    Velocity.Zero
                }
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                isTopReached = false
                return Velocity.Zero
            }
        }
}

const val expandedAnchor = 2
const val collapsedAnchor = 1
const val dismissedAnchor = 0

@Composable
fun rememberBottomSheetState(
    dismissedBound: Dp,
    expandedBound: Dp,
    collapsedBound: Dp = dismissedBound,
    initialAnchor: Int = dismissedAnchor,
): BottomSheetState {
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    var previousAnchor by rememberSaveable {
        mutableIntStateOf(initialAnchor)
    }
    val animatable = remember {
        Animatable(0.dp, Dp.VectorConverter)
    }

    // The bounds follow the window, so they change continuously while a split-screen or
    // freeform window is being resized. Two things used to happen on every change, both
    // inside a `remember` block — i.e. during composition:
    //
    //  1. `animatable.updateBounds(...)`, which writes Animatable state. Writing state
    //     during composition while the object is also being read in the same composition
    //     is what Compose warns about and can loop on.
    //  2. `coroutineScope.launch { animatable.animateTo(...) }`, which started a *new*
    //     animation per resize frame, each competing with the last.
    //
    // Neither is needed. `updateBounds` keeps the current value inside the new bounds
    // (Animatable clamps on assignment), and the anchor is only worth re-animating to when
    // it actually changes rather than whenever the numbers do.
    val bottomSheetState =
        remember(coroutineScope, density) {
            BottomSheetState(
                draggableState = DraggableState { delta ->
                    coroutineScope.launch {
                        animatable.snapTo(animatable.value - with(density) { delta.toDp() })
                    }
                },
                onAnchorChanged = { previousAnchor = it },
                coroutineScope = coroutineScope,
                animatable = animatable,
                collapsedBound = collapsedBound
            )
        }

    // Keep the bounds current, then settle on the remembered anchor. Doing it in effects
    // keeps composition pure, and only moving when the anchor's target moved avoids an
    // animation storm during a resize.
    LaunchedEffect(bottomSheetState, dismissedBound, expandedBound, collapsedBound) {
        animatable.updateBounds(dismissedBound.coerceAtMost(expandedBound), expandedBound)
        bottomSheetState.updateCollapsedBound(collapsedBound)
    }

    val anchorTarget =
        when (previousAnchor) {
            expandedAnchor -> expandedBound
            collapsedAnchor -> collapsedBound
            dismissedAnchor -> dismissedBound
            else -> error("Unknown BottomSheet anchor")
        }

    LaunchedEffect(bottomSheetState, anchorTarget) {
        animatable.animateTo(anchorTarget, NavigationBarAnimationSpec)
    }

    return bottomSheetState
}

/**
 * Fraction of the way from collapsed to expanded, clamped to `0f..1f`.
 *
 * Returns `0f` when the sheet has no room to expand, which happens in a freeform window or
 * a split-screen pane shorter than the chrome (insets + nav bar + mini-player). The
 * division used to be unguarded, and the resulting NaN silently disabled the player: see
 * the note on [BottomSheetState.progress].
 *
 * Extracted so the degenerate cases can be unit-tested without a Compose harness.
 */
internal fun sheetProgress(
    value: Dp,
    collapsedBound: Dp,
    expandedBound: Dp,
): Float {
    val range = expandedBound - collapsedBound
    if (range.value <= 0f) return 0f
    val raw = 1f - (expandedBound - value) / range
    // `coerceIn` does not sanitise NaN, so check explicitly.
    return if (raw.isNaN()) 0f else raw.coerceIn(0f, 1f)
}
