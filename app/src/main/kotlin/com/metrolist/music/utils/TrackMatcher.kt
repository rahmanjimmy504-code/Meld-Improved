/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

/**
 * Picks the best search result for an imported track.
 *
 * The importer used to take `items.firstOrNull()` from a `FILTER_SONG` search, which is why
 * a playlist of, say, "Yesterday" would come back with a cover, a live version, or a karaoke
 * track depending on the ranking of the day. There was also no way to notice: an unmatched
 * row produced either the wrong song or nothing, silently.
 *
 * Matching here is deliberately conservative. A wrong match is worse than no match, because
 * the user gets a playlist that looks complete but plays the wrong music — and there is no
 * obvious signal that anything went wrong.
 *
 * Alongside this, the resolver *prefers an exact id*: when the export named a video id we
 * fetch that video directly and never search at all, so this scoring only runs for services
 * that do not ship ids (Spotify, Apple, Deezer, Tidal).
 */
object TrackMatcher {
    /** Below this, we report the track as unmatched rather than guess. */
    const val MIN_SCORE = 0.55

    /** Candidates within this fraction of the best score are treated as a tie. */
    private const val TIE_MARGIN = 0.02

    /** A duration difference beyond this many seconds means it is a different recording. */
    private const val DURATION_TOLERANCE_SEC = 10

    /** Artist agreement below this counts as a contradiction, not a weak match. */
    private const val ARTIST_CONTRADICTION_BELOW = 0.5

    /**
     * Hard ceiling applied when the artists contradict, whatever the title says.
     *
     * A multiplier is not enough: the worst case (exact title, unrelated artist) scores
     * 0.662, and a 0.9 factor only brings that to 0.595 — still above [MIN_SCORE]. The cap
     * has to sit below the threshold so "different performer" can never be accepted, and
     * the gap must exceed the 0.05 duration bonus, or a matching length would lift it back
     * over the line.
     */
    private const val ARTIST_CONTRADICTION_CAP = 0.45

    /**
     * A search hit, reduced to what matching needs.
     *
     * Deliberately not the innertube `SongItem` so this stays unit-testable without the API.
     */
    data class Candidate(
        val id: String,
        val title: String,
        val artists: List<String>,
        val durationSec: Int? = null,
    )

    /** The outcome of matching one imported track. */
    sealed interface Match {
        /** The track was identified confidently. */
        data class Found(
            val id: String,
            val score: Double,
        ) : Match

        /** Nothing scored well enough; [best] is what we nearly took, for the report. */
        data class Ambiguous(
            val best: Candidate?,
            val bestScore: Double,
        ) : Match

        /** No candidates at all. */
        data object None : Match
    }

    /**
     * Score a candidate against the imported track.
     *
     * The weights are not a straight average, because the failure that matters most is a
     * *cover*: a karaoke or tribute upload has the exact title and a completely different
     * artist. With a 60/40 split that scores 0.66 — comfortably above any usable threshold —
     * so a perfect title match had to stop being sufficient on its own.
     *
     * Artist agreement therefore multiplies the result as well as contributing to it:
     *
     * * Both sides name an artist and they disagree -> at most 0.65. A title match alone is
     *   never enough to accept a different performer, no matter how exact it is.
     * * An artist is missing on either side -> no veto, because some exports omit it and
     *   refusing every such row would make the importer useless.
     * * Durations disagreeing by more than [DURATION_TOLERANCE_SEC] -> penalised, since a
     *   different length means a different recording (live cut, extended mix, compilation).
     */
    fun score(
        track: ImportedTrack,
        candidate: Candidate,
    ): Double {
        val titleScore = similarity(track.title, candidate.title)
        val artistScore = artistSimilarity(track.artists, candidate.artists)
        val artistKnown = track.artists.any { normaliseArtist(it).isNotEmpty() } &&
            candidate.artists.any { normaliseArtist(it).isNotEmpty() }

        var score = titleScore * 0.6 + artistScore * 0.4

        if (artistKnown && artistScore < ARTIST_CONTRADICTION_BELOW) {
            score = score.coerceAtMost(ARTIST_CONTRADICTION_CAP)
        }

        val trackDuration = track.durationSec
        val candidateDuration = candidate.durationSec
        if (trackDuration != null && candidateDuration != null && trackDuration > 0) {
            val delta = kotlin.math.abs(trackDuration - candidateDuration)
            score =
                if (delta <= DURATION_TOLERANCE_SEC) {
                    // Small bonus, capped: duration confirms but cannot rescue a bad title.
                    score + 0.05
                } else {
                    // A different length is a different recording.
                    score - 0.25
                }
        }

        return score.coerceIn(0.0, 1.0)
    }

    /**
     * Choose among candidates.
     *
     * Ties are reported as [Match.Ambiguous] rather than broken arbitrarily — two candidates
     * scoring identically means the metadata does not distinguish them, and picking one at
     * random is how wrong songs end up in a playlist.
     */
    fun pick(
        track: ImportedTrack,
        candidates: List<Candidate>,
    ): Match {
        if (candidates.isEmpty()) return Match.None

        val scored =
            candidates
                .map { it to score(track, it) }
                .sortedByDescending { it.second }

        val (bestCandidate, bestScore) = scored.first()

        if (bestScore < MIN_SCORE) return Match.Ambiguous(bestCandidate, bestScore)

        val contender = scored.getOrNull(1)
        if (contender != null && (bestScore - contender.second) < TIE_MARGIN) {
            return Match.Ambiguous(bestCandidate, bestScore)
        }

        return Match.Found(bestCandidate.id, bestScore)
    }

    /**
     * Typical similarity of two titles, tolerant of the decorations exports add.
     *
     * `"Never Gonna Give You Up (Official Video)"`, `"Never Gonna Give You Up - Remastered
     * 2011"` and `"Never Gonna Give You Up"` are the same song and must not be distinguished
     * by that suffix.
     */
    internal fun similarity(
        a: String,
        b: String,
    ): Double {
        val normalisedA = normaliseTitle(a)
        val normalisedB = normaliseTitle(b)

        if (normalisedA.isEmpty() || normalisedB.isEmpty()) return 0.0

        // Cheap exact win before doing any distance work.
        if (normalisedA == normalisedB) return 1.0
        if (normalisedA.contains(normalisedB) || normalisedB.contains(normalisedA)) return 0.9

        return 1.0 - levenshteinRatio(normalisedA, normalisedB)
    }

    /**
     * How well the artist lists agree, ignoring order and "feat." decorations.
     *
     * A missing artist on either side is treated as neutral (0.5) rather than a mismatch,
     * because some exports simply do not carry one.
     */
    internal fun artistSimilarity(
        expected: List<String>,
        actual: List<String>,
    ): Double {
        if (expected.isEmpty() || actual.isEmpty()) return 0.5

        val expectedNormalised = expected.map(::normaliseArtist).filter { it.isNotEmpty() }
        val actualNormalised = actual.map(::normaliseArtist).filter { it.isNotEmpty() }

        if (expectedNormalised.isEmpty() || actualNormalised.isEmpty()) return 0.5

        // Score by the best pairwise agreement: a track by "A feat. B" matches a candidate
        // credited to "A" as well as one credited to "A, B".
        var total = 0.0
        expectedNormalised.forEach { expectedName ->
            val best =
                actualNormalised.maxOf { actualName ->
                    when {
                        expectedName == actualName -> 1.0
                        expectedName.contains(actualName) || actualName.contains(expectedName) -> 0.9
                        else -> 1.0 - levenshteinRatio(expectedName, actualName)
                    }
                }
            total += best
        }

        return (total / expectedNormalised.size).coerceIn(0.0, 1.0)
    }

    /** Strip the decorations that exports and uploaders disagree about. */
    internal fun normaliseTitle(title: String): String {
        var result = title.lowercase()

        // Drop bracketed and dash-separated qualifiers: "(Official Video)", "[Remastered]",
        // " - Remastered 2011", "feat. X".
        listOf(
            Regex("\\([^)]*\\)"),
            Regex("\\[[^\\]]*]"),
            Regex("\\s-\\s.*$"),
            Regex("\\sfeat\\..*$"),
            Regex("\\sft\\..*$"),
            Regex("\\sfeaturing\\s.*$"),
        ).forEach { result = result.replace(it, " ") }

        return result.filter { it.isLetterOrDigit() }
    }

    /** Reduce an artist to letters and digits so "A & B" and "A and B" agree. */
    internal fun normaliseArtist(artist: String): String =
        artist
            .lowercase()
            .replace("&", "and")
            .filter { it.isLetterOrDigit() }

    /**
     * Levenshtein distance as a 0..1 ratio of the longer string.
     *
     * Iterative two-row implementation: these strings are short, but a recursive version is a
     * stack-overflow trap with long titles.
     */
    private fun levenshteinRatio(
        a: String,
        b: String,
    ): Double {
        if (a == b) return 0.0
        if (a.isEmpty()) return 1.0
        if (b.isEmpty()) return 1.0

        val longer = maxOf(a.length, b.length)
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)

        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] =
                    minOf(
                        current[j - 1] + 1,
                        previous[j] + 1,
                        previous[j - 1] + cost,
                    )
            }
            val swap = previous
            previous = current
            current = swap
        }

        return previous[b.length].toDouble() / longer
    }
}
