/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for choosing a search result to match an imported track.
 *
 * The failure this guards against is the old `items.firstOrNull()` behaviour, which took
 * whatever the search returned first. These cases are all situations where the first result
 * is *not* the right one.
 */
class TrackMatcherTest {
    private fun track(
        title: String,
        artists: List<String> = emptyList(),
        durationSec: Int? = null,
    ) = ImportedTrack(title = title, artists = artists, durationSec = durationSec)

    private fun candidate(
        id: String,
        title: String,
        artists: List<String> = emptyList(),
        durationSec: Int? = null,
    ) = TrackMatcher.Candidate(id = id, title = title, artists = artists, durationSec = durationSec)

    // --- Title similarity -------------------------------------------------------------

    @Test
    fun `identical titles score one`() {
        assertEquals(1.0, TrackMatcher.similarity("Yesterday", "Yesterday"), 0.001)
    }

    @Test
    fun `title case and punctuation are ignored`() {
        assertEquals(1.0, TrackMatcher.similarity("Yesterday", "YESTERDAY"), 0.001)
    }

    @Test
    fun `a video decoration does not change the title`() {
        // This is the exact noise that makes firstOrNull() pick the wrong upload.
        assertEquals(
            1.0,
            TrackMatcher.similarity("Yesterday", "Yesterday (Official Video)"),
            0.001,
        )
    }

    @Test
    fun `a remaster suffix does not change the title`() {
        assertEquals(
            1.0,
            TrackMatcher.similarity("Yesterday", "Yesterday - Remastered 2011"),
            0.001,
        )
    }

    @Test
    fun `feat decoration does not change the title`() {
        assertEquals(
            1.0,
            TrackMatcher.similarity("Sunflower", "Sunflower (feat. Swae Lee)"),
            0.001,
        )
    }

    @Test
    fun `different titles score low`() {
        assertTrue(TrackMatcher.similarity("Yesterday", "Bohemian Rhapsody") < 0.5)
    }

    @Test
    fun `a cover with a bracketed suffix is still recognised as a cover by artist`() {
        // Title similarity alone cannot tell these apart — that is what the artist term is for.
        assertTrue(TrackMatcher.similarity("Yesterday", "Yesterday (Cover)") > 0.8)
    }

    // --- Artist similarity ------------------------------------------------------------

    @Test
    fun `same artist scores one`() {
        assertEquals(
            1.0,
            TrackMatcher.artistSimilarity(listOf("The Beatles"), listOf("The Beatles")),
            0.001,
        )
    }

    @Test
    fun `artist order does not matter`() {
        assertEquals(
            1.0,
            TrackMatcher.artistSimilarity(
                listOf("Calvin Harris", "Dua Lipa"),
                listOf("Dua Lipa", "Calvin Harris"),
            ),
            0.001,
        )
    }

    @Test
    fun `a featured artist does not hurt the score`() {
        // Exports often carry only the lead artist; the match must not be penalised.
        assertTrue(
            TrackMatcher.artistSimilarity(
                listOf("Post Malone"),
                listOf("Post Malone", "Swae Lee"),
            ) > 0.8,
        )
    }

    @Test
    fun `an ampersand matches the word and`() {
        assertEquals(
            1.0,
            TrackMatcher.artistSimilarity(listOf("Simon & Garfunkel"), listOf("Simon and Garfunkel")),
            0.001,
        )
    }

    @Test
    fun `different artists score low`() {
        assertTrue(
            TrackMatcher.artistSimilarity(listOf("The Beatles"), listOf("Karaoke Hits Band")) < 0.5,
        )
    }

    @Test
    fun `a missing artist is neutral rather than a mismatch`() {
        assertEquals(0.5, TrackMatcher.artistSimilarity(emptyList(), listOf("The Beatles")), 0.001)
    }

    // --- Duration ---------------------------------------------------------------------

    @Test
    fun `a matching duration nudges the score up`() {
        val withoutDuration = TrackMatcher.score(track("Yesterday", listOf("The Beatles")), candidate("a", "Yesterday", listOf("The Beatles")))
        val withDuration =
            TrackMatcher.score(
                track("Yesterday", listOf("The Beatles"), durationSec = 125),
                candidate("a", "Yesterday", listOf("The Beatles"), durationSec = 128),
            )

        assertTrue("matching duration must not reduce the score", withDuration >= withoutDuration)
    }

    @Test
    fun `a mismatched duration penalises the score`() {
        val matched =
            TrackMatcher.score(
                track("Yesterday", listOf("The Beatles"), durationSec = 125),
                candidate("a", "Yesterday", listOf("The Beatles"), durationSec = 126),
            )
        // A 6-minute "Yesterday" is a live cut, a mashup, or a compilation upload.
        val mismatched =
            TrackMatcher.score(
                track("Yesterday", listOf("The Beatles"), durationSec = 125),
                candidate("a", "Yesterday", listOf("The Beatles"), durationSec = 370),
            )

        assertTrue("a very different length must score lower", mismatched < matched)
    }

    // --- Picking ----------------------------------------------------------------------

    @Test
    fun `picks the right song over an earlier wrong one`() {
        // The old code took the first item. Here the first item is a karaoke cover by a
        // different artist; the third is the actual recording.
        val candidates =
            listOf(
                candidate("karaoke", "Yesterday", listOf("Karaoke All Stars"), durationSec = 125),
                candidate("live", "Yesterday (Live)", listOf("The Beatles"), durationSec = 340),
                candidate("studio", "Yesterday", listOf("The Beatles"), durationSec = 125),
            )

        val match = TrackMatcher.pick(track("Yesterday", listOf("The Beatles"), 125), candidates)

        assertTrue("expected a confident match, got $match", match is TrackMatcher.Match.Found)
        assertEquals("studio", (match as TrackMatcher.Match.Found).id)
    }

    @Test
    fun `reports ambiguous rather than guessing between identical candidates`() {
        // Two uploads of the same song: identical metadata. Picking either is arbitrary.
        val candidates =
            listOf(
                candidate("upload1", "Yesterday", listOf("The Beatles"), 125),
                candidate("upload2", "Yesterday", listOf("The Beatles"), 125),
            )

        val match = TrackMatcher.pick(track("Yesterday", listOf("The Beatles"), 125), candidates)

        assertTrue("a tie must not be resolved arbitrarily, got $match", match is TrackMatcher.Match.Ambiguous)
    }

    @Test
    fun `reports ambiguous when nothing scores well enough`() {
        val candidates = listOf(candidate("x", "Completely Different Song", listOf("Nobody")))

        val match = TrackMatcher.pick(track("Yesterday", listOf("The Beatles")), candidates)

        assertTrue(match is TrackMatcher.Match.Ambiguous)
    }

    @Test
    fun `reports none when the search returned nothing`() {
        val match = TrackMatcher.pick(track("Yesterday", listOf("The Beatles")), emptyList())

        assertTrue(match is TrackMatcher.Match.None)
    }

    @Test
    fun `a cover by a different artist is rejected`() {
        // The single most common wrong match: same title, wrong performer.
        val candidates = listOf(candidate("cover", "Yesterday", listOf("Some Cover Band"), 125))

        val match = TrackMatcher.pick(track("Yesterday", listOf("The Beatles"), 125), candidates)

        assertTrue("a cover must not be accepted, got $match", match is TrackMatcher.Match.Ambiguous)
    }

    @Test
    fun `a perfect title with a wrong artist cannot reach the threshold alone`() {
        // Regression: the first version weighted title 0.6 / artist 0.4 with no veto, so a
        // karaoke upload with an exact title and an unrelated artist scored 0.662 and was
        // accepted. Title similarity must never be sufficient on its own when both sides
        // name a performer.
        val score =
            TrackMatcher.score(
                track("Yesterday", listOf("The Beatles")),
                candidate("cover", "Yesterday", listOf("Some Cover Band")),
            )

        assertTrue(
            "a different artist must keep the score below MIN_SCORE, got $score",
            score < TrackMatcher.MIN_SCORE,
        )
    }

    @Test
    fun `an exact title and artist still scores one`() {
        val score =
            TrackMatcher.score(
                track("Yesterday", listOf("The Beatles")),
                candidate("a", "Yesterday", listOf("The Beatles")),
            )

        assertEquals(1.0, score, 0.001)
    }

    @Test
    fun `a missing artist does not veto the match`() {
        // Some exports carry no artist column at all; refusing those rows would make the
        // importer useless for them.
        val score =
            TrackMatcher.score(
                track("Yesterday"),
                candidate("a", "Yesterday", listOf("The Beatles")),
            )

        assertTrue("a missing artist must still allow a match, got $score", score >= TrackMatcher.MIN_SCORE)
    }

    @Test
    fun `stores the score on a match`() {
        val match =
            TrackMatcher.pick(
                track("Yesterday", listOf("The Beatles")),
                listOf(candidate("a", "Yesterday", listOf("The Beatles"))),
            ) as TrackMatcher.Match.Found

        assertTrue(match.score > 0.9)
    }
}
