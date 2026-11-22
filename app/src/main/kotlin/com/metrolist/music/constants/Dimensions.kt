/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.constants

import androidx.compose.animation.core.Spring
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.dp

const val CONTENT_TYPE_HEADER = 0
const val CONTENT_TYPE_LIST = 1
const val CONTENT_TYPE_SONG = 2
const val CONTENT_TYPE_ARTIST = 3
const val CONTENT_TYPE_ALBUM = 4
const val CONTENT_TYPE_PLAYLIST = 5

val NavigationBarHeight = 80.dp
val SlimNavBarHeight = 64.dp
val MiniPlayerHeight = 64.dp
val MinMiniPlayerHeight = 16.dp
val MiniPlayerBottomSpacing = 8.dp // Space between MiniPlayer and NavigationBar
val QueuePeekHeight = 64.dp
val AppBarHeight = 64.dp

val ListItemHeight = 64.dp
val SuggestionItemHeight = 56.dp
val SearchFilterHeight = 48.dp
val ListThumbnailSize = 48.dp
val SmallGridThumbnailHeight = 104.dp
val GridThumbnailHeight = 128.dp
val AlbumThumbnailSize = 144.dp

val ThumbnailCornerRadius = 3.dp

val PlayerHorizontalPadding = 32.dp

/**
 * Below this window height the Now Playing screen switches to its compact layout:
 * smaller spacers, a shorter transport row and a smaller title thumbnail.
 *
 * Chosen so that a 50/50 split in landscape (roughly 360–400dp of height on a typical
 * phone) uses the compact layout, while a full-screen phone in landscape (>= 411dp) keeps
 * the regular one.
 */
val CompactPlayerHeightThreshold = 420.dp

/** Narrower windows lose the decorative padding before anything functional. */
val CompactPlayerWidthThreshold = 360.dp

/**
 * Height reserved for the album art / lyrics pane when the player is in its compact
 * layout. Small enough that the transport row always fits, large enough to stay tappable
 * (the artwork doubles as the seek surface).
 */
val MinArtworkHeightInCompactLayout = 72.dp

/**
 * Minimum window width for the navigation rail. Below this the bottom bar is kept, since
 * an 80dp rail plus content padding leaves too little for the content itself.
 */
val MinWidthForNavigationRail = 480.dp

val NavigationBarAnimationSpec = spring<Dp>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow
)

val BottomSheetAnimationSpec = spring<Dp>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow
)

val BottomSheetSoftAnimationSpec = spring<Dp>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessLow
)
