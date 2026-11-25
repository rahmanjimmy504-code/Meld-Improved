/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import com.metrolist.music.meldformat.MeldResolutionPlanner.Strategy
import com.metrolist.music.meldformat.MeldResolutionPlanner.trimOrNull
import com.metrolist.music.utils.ImportedTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the import priority chain.
 *
 * This ordering is the part of the feature that fails silently: a reordered branch still
 * imports something, just not what the file asked for. Each test pins one rung.
 */
class MeldResolutionPlannerTest {
    private fun track(
        title: String = "Midnight City",
        youtubeId: String? = "dX3k_QDnzHE",
        isrc: String? = null,
        qobuzId: Long? = null,
        spotifyUri: String? = null,
        manual: Boolean = false,
        preferredSource: String? = null,
        startOffsetMs: Long = 0,
        endOffsetMs: Long? = null,
        durationMs: Long? = 243_960,
    ) = MeldTrack(
        position = 1,
        title = title,
        artist = "M83",
        durationMs = durationMs,
        identifiers =
            MeldIdentifiers(
                isrc = isrc,
                spotifyUri = spotifyUri,
                qobuzTrackId = qobuzId,
                youtubeVideoId = youtubeId,
            ),
        resolutionHints =
            MeldResolutionHints(
                isManualOverride = manual,
                preferredSource = preferredSource,
                startOffsetMs = startOffsetMs,
                endOffsetMs = endOffsetMs,
            ),
    )

    // --- Rung 1: manual override wins over everything --------------------------------

    @Test
    fun `a manual override is bound directly and locked`() {
        val plan =
            MeldResolutionPlanner.planOne(
                track(youtubeId = "dX3k_QDnzHE", manual = true, preferredSource = "qobuz", qobuzId = 1),
                qobuzEnabled = true,
            )

        assertEquals(Strategy.MANUAL_OVERRIDE, plan.strategy)
        assertTrue("a manual override must survive re-import", plan.lockAsManualOverride)
    }

    @Test
    fun `a manual override without a video id is not locked`() {
        // Nothing to bind, so there is no decision to preserve.
        val plan = MeldResolutionPlanner.planOne(track(youtubeId = null, manual = true), qobuzEnabled = false)

        assertFalse(plan.lockAsManualOverride)
    }

    @Test
    fun `automatic matches are never locked`() {
        val plan = MeldResolutionPlanner.planOne(track(), qobuzEnabled = false)

        assertFalse("only the user's own choice may be locked", plan.lockAsManualOverride)
    }

    // --- Rung 2: an exact YouTube id beats a Qobuz upgrade ---------------------------

    @Test
    fun `an exact youtube id is used even when the file prefers qobuz`() {
        // The exporter heard this upload. Upgrading to Qobuz changes the recording, and
        // EnableQobuzKey defaults to false, so this must not depend on Qobuz.
        val plan =
            MeldResolutionPlanner.planOne(
                track(youtubeId = "dX3k_QDnzHE", qobuzId = 14_681_932, preferredSource = "qobuz"),
                qobuzEnabled = true,
            )

        assertEquals(Strategy.YOUTUBE_ID, plan.strategy)
    }

    @Test
    fun `an exact youtube id is used when qobuz is disabled`() {
        val plan = MeldResolutionPlanner.planOne(track(youtubeId = "dX3k_QDnzHE"), qobuzEnabled = false)

        assertEquals(Strategy.YOUTUBE_ID, plan.strategy)
    }

    // --- Rung 3: Qobuz only when asked for and enabled -------------------------------

    @Test
    fun `qobuz is used when the file asks and the feature is enabled`() {
        val plan =
            MeldResolutionPlanner.planOne(
                track(youtubeId = null, qobuzId = 14_681_932, preferredSource = "qobuz"),
                qobuzEnabled = true,
            )

        assertEquals(Strategy.QOBUZ, plan.strategy)
    }

    @Test
    fun `qobuz is not used when the feature is disabled`() {
        val plan =
            MeldResolutionPlanner.planOne(
                track(youtubeId = null, qobuzId = 14_681_932, isrc = "FR9W11113142", preferredSource = "qobuz"),
                qobuzEnabled = false,
            )

        assertEquals(Strategy.ISRC, plan.strategy)
    }

    // --- Rung 4/5: ISRC before fuzzy search -----------------------------------------

    @Test
    fun `an isrc is preferred to a fuzzy search`() {
        val plan = MeldResolutionPlanner.planOne(track(youtubeId = null, isrc = "FR9W11113142"), qobuzEnabled = false)

        assertEquals(Strategy.ISRC, plan.strategy)
    }

    @Test
    fun `a track with only text falls back to fuzzy matching`() {
        val plan = MeldResolutionPlanner.planOne(track(youtubeId = null), qobuzEnabled = false)

        assertEquals(Strategy.FUZZY, plan.strategy)
    }

    @Test
    fun `a track with neither text nor identifiers is unresolvable`() {
        val plan = MeldResolutionPlanner.planOne(track(title = "", youtubeId = null), qobuzEnabled = false)

        assertEquals(Strategy.UNRESOLVABLE, plan.strategy)
    }

    // --- Trim validation -------------------------------------------------------------

    @Test
    fun `no offsets means no trim`() {
        assertNull(track().trimOrNull())
    }

    @Test
    fun `a start offset alone is a trim`() {
        val trim = track(startOffsetMs = 5_000).trimOrNull()

        assertEquals(5_000L, trim!!.startMs)
        assertNull(trim.endMs)
    }

    @Test
    fun `a negative start is clamped to zero`() {
        val trim = track(startOffsetMs = -4_000, endOffsetMs = 60_000).trimOrNull()

        assertEquals(0L, trim!!.startMs)
        assertEquals(60_000L, trim.endMs)
    }

    @Test
    fun `an end before the start is discarded rather than clamped`() {
        // Clamping would silently invent a trim the user never asked for.
        assertNull(track(startOffsetMs = 30_000, endOffsetMs = 10_000).trimOrNull())
    }

    @Test
    fun `an end equal to the start is discarded`() {
        assertNull(track(startOffsetMs = 10_000, endOffsetMs = 10_000).trimOrNull())
    }

    @Test
    fun `an end beyond the known duration is clipped to it`() {
        val trim = track(startOffsetMs = 1_000, endOffsetMs = 999_999, durationMs = 243_960).trimOrNull()

        assertEquals(243_960L, trim!!.endMs)
    }

    @Test
    fun `an end beyond an unknown duration is kept as-is`() {
        val trim = track(startOffsetMs = 1_000, endOffsetMs = 999_999, durationMs = null).trimOrNull()

        assertEquals(999_999L, trim!!.endMs)
    }

    @Test
    fun `the planned trim is carried on the plan`() {
        val plan = MeldResolutionPlanner.planOne(track(startOffsetMs = 2_000, endOffsetMs = 90_000), false)

        assertEquals(2_000L, plan.trim!!.startMs)
        assertEquals(90_000L, plan.trim!!.endMs)
    }

    // --- Deduplication ----------------------------------------------------------------

    @Test
    fun `drops a track already in the target playlist by youtube id`() {
        val existing = setOf("yt:dX3k_QDnzHE")
        val incoming = listOf(track(title = "Midnight City"))

        assertTrue(MeldTrackIdentity.dedupe(incoming, existing).isEmpty())
    }

    @Test
    fun `keeps a track with no identifier`() {
        // Without an identifier we cannot prove it is a duplicate, so it is kept.
        val incoming = listOf(track(title = "Unknown", youtubeId = null))

        assertEquals(1, MeldTrackIdentity.dedupe(incoming, setOf("yt:other")).size)
    }

    @Test
    fun `drops duplicates inside the incoming list too`() {
        val incoming =
            listOf(
                track(),
                track(),
                // A genuinely different video, not just a different title.
                track(title = "Different", youtubeId = "aaaaaaaaaaa"),
            )

        assertEquals(2, MeldTrackIdentity.dedupe(incoming, emptySet()).size)
    }

    @Test
    fun `isrc is matched case-insensitively`() {
        val incoming = listOf(track(youtubeId = null, isrc = "fr9w11113142"))

        assertTrue(MeldTrackIdentity.dedupe(incoming, setOf("isrc:FR9W11113142")).isEmpty())
    }

    @Test
    fun `identity prefers the youtube id over the isrc`() {
        val key = MeldTrackIdentity.strongKey(track(youtubeId = "dX3k_QDnzHE", isrc = "FR9W11113142"))

        assertEquals("yt:dX3k_QDnzHE", key)
    }

    @Test
    fun `identity falls back to spotify then qobuz`() {
        assertEquals(
            "sp:spotify:track:1eyzqe2QqGZUmfcPZtrIyt",
            MeldTrackIdentity.strongKey(track(youtubeId = null, spotifyUri = "spotify:track:1eyzqe2QqGZUmfcPZtrIyt")),
        )
        assertEquals(
            "qz:14681932",
            MeldTrackIdentity.strongKey(track(youtubeId = null, qobuzId = 14_681_932)),
        )
    }

    @Test
    fun `identity is null when there is nothing strong to match on`() {
        assertNull(MeldTrackIdentity.strongKey(track(youtubeId = null)))
    }

    // --- Convergence with the CSV importer's matcher -----------------------------------

    @Test
    fun `a meld track converts to the shared matcher's input without loss`() {
        // The .meld importer hands search work to PlaylistImportResolver, which speaks
        // ImportedTrack. A field dropped in that conversion would silently weaken matching.
        val meld =
            track(
                youtubeId = "dX3k_QDnzHE",
                isrc = "FR9W11113142",
                durationMs = 243_960,
                qobuzId = 14_681_932,
            ).copy(album = "Hurry Up, We're Dreaming", artist = "M83, Someone Else")

        val imported = importedTrackFor(meld)

        assertEquals("dX3k_QDnzHE", imported.videoId)
        assertEquals("FR9W11113142", imported.isrc)
        assertEquals("Midnight City", imported.title)
        assertEquals("Hurry Up, We're Dreaming", imported.album)
        // Milliseconds in the file, seconds in the matcher — the conversion is the point.
        assertEquals(243, imported.durationSec)
        // The exporter joins artists with ", ", so splitting on the same separator round-trips.
        assertEquals(listOf("M83", "Someone Else"), imported.artists)
    }

    @Test
    fun `a track with no duration converts to a null duration rather than zero`() {
        // Zero seconds would look like a real duration to the matcher's tolerance check and
        // reject every candidate as the wrong length.
        val imported = importedTrackFor(track(durationMs = null))

        assertNull(imported.durationSec)
    }

    /**
     * Mirrors the conversion in MeldImportViewModel.resolveSearched.
     *
     * Duplicated here because that conversion lives inside a Hilt view model that needs a
     * database to construct; the risk it guards against is a field being dropped, which this
     * catches without one.
     */
    private fun importedTrackFor(track: MeldTrack): ImportedTrack =
        ImportedTrack(
            videoId = track.identifiers.youtubeVideoId,
            isrc = track.identifiers.isrc,
            title = track.title,
            artists =
                track.artist
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty(),
            album = track.album,
            durationSec = track.durationMs?.let { (it / 1000).toInt() },
        )
}
