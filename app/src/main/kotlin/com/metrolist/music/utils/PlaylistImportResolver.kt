/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.models.WatchEndpoint
import com.metrolist.music.db.entities.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber

/**
 * Turns [ImportedTrack]s into real YouTube video ids.
 *
 * Two paths, and the order matters:
 *
 * 1. **Exact id** — the export named a video. Fetch it directly with the `next` endpoint.
 *    No search, no guessing, no wrong song. This is the common case for Meld and YouTube
 *    Music takeout exports.
 * 2. **Search** — Spotify/Apple/Deezer/Tidal ship no YouTube id, so the only option is a
 *    search. The result is scored by [TrackMatcher] rather than taken first.
 *
 * The old importer always did a search and always took the first result, even when it held
 * an exact id, which is why imports produced wrong songs.
 */
class PlaylistImportResolver(
    private val searchConcurrency: Int = 8,
) {
    /** What happened to one track, so the UI can report it honestly. */
    data class Outcome(
        val track: ImportedTrack,
        val videoId: String?,
        val how: Resolution,
    ) {
        val isMatched: Boolean get() = videoId != null
    }

    enum class Resolution {
        /** Came from an id the export supplied. */
        EXACT_ID,

        /** Matched by scoring a search result. */
        SEARCHED,

        /** Scored too low, tied, or nothing came back. */
        UNMATCHED,
    }

    /** Aggregate result: the ids in playlist order, plus the per-track report. */
    data class Result(
        val outcomes: List<Outcome>,
    ) {
        val songIds: List<String> get() = outcomes.mapNotNull { it.videoId }.distinct()
        val matched: List<Outcome> get() = outcomes.filter { it.isMatched }
        val unmatched: List<Outcome> get() = outcomes.filterNot { it.isMatched }

        val exactIdCount: Int get() = outcomes.count { it.how == Resolution.EXACT_ID }
        val searchedCount: Int get() = outcomes.count { it.how == Resolution.SEARCHED }
    }

    /**
     * Resolve every track, preserving input order.
     *
     * Concurrency is bounded because the innertube endpoint starts throttling well before
     * the old semaphore of 15 was reached.
     */
    suspend fun resolve(
        tracks: List<ImportedTrack>,
        onProgress: (completed: Int, total: Int, currentTitle: String) -> Unit = { _, _, _ -> },
    ): Result = kotlinx.coroutines.coroutineScope {
        val total = tracks.size
        if (total == 0) return@coroutineScope Result(emptyList())

        val semaphore = Semaphore(searchConcurrency)
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val outcomes = arrayOfNulls<Outcome>(total)

        val jobs =
            tracks.mapIndexed { index, track ->
                async {
                    semaphore.withPermit {
                        val outcome =
                            try {
                                resolveOne(track)
                            } catch (e: Exception) {
                                Timber.tag("PlaylistImport").w(e, "Failed to resolve ${track.title}")
                                Outcome(track, null, Resolution.UNMATCHED)
                            }
                        outcomes[index] = outcome
                        val done = completed.incrementAndGet()
                        onProgress(done, total, track.title)
                    }
                }
            }
        jobs.forEach { it.await() }

        Result(outcomes.filterNotNull())
    }

    private suspend fun resolveOne(track: ImportedTrack): Outcome {
        // Path 1: the export already knows the video.
        val exactId = track.videoId
        if (exactId != null) {
            val item = fetchByVideoId(exactId)
            if (item != null) return Outcome(track, item.id, Resolution.EXACT_ID)
            // The id was stale or region-blocked. Fall through to a search rather than
            // silently dropping the track.
            Timber.tag("PlaylistImport").i("Video $exactId unavailable, searching instead")
        }

        // Path 2: search, then score.
        val candidates = searchCandidates(track)
        return when (val match = TrackMatcher.pick(track, candidates)) {
            is TrackMatcher.Match.Found -> Outcome(track, match.id, Resolution.SEARCHED)
            else -> {
                Timber.tag("PlaylistImport")
                    .i("No confident match for '${track.title}': $match")
                Outcome(track, null, Resolution.UNMATCHED)
            }
        }
    }

    /** Fetch authoritative metadata for a known video id. */
    private suspend fun fetchByVideoId(videoId: String): SongItem? =
        YouTube
            .next(WatchEndpoint(videoId = videoId))
            .getOrNull()
            ?.items
            ?.firstOrNull { it.id == videoId }

    /**
     * Search by title + artist, which is all a Spotify/Apple export gives us.
     *
     * `FILTER_SONG` keeps out videos, albums and playlists; the result is still ranked by
     * relevance, which is exactly why it then gets scored instead of trusted.
     */
    private suspend fun searchCandidates(track: ImportedTrack): List<TrackMatcher.Candidate> {
        val query =
            buildString {
                append(track.title)
                if (track.artists.isNotEmpty()) {
                    append(' ')
                    append(track.artists.joinToString(" "))
                }
            }.trim()

        if (query.isEmpty()) return emptyList()

        return YouTube
            .search(query, YouTube.SearchFilter.FILTER_SONG)
            .getOrNull()
            ?.items
            ?.filterIsInstance<SongItem>()
            ?.distinctBy { it.id }
            ?.map { item ->
                TrackMatcher.Candidate(
                    id = item.id,
                    title = item.title,
                    artists = item.artists?.map { it.name }.orEmpty(),
                    durationSec = item.duration,
                )
            }.orEmpty()
    }

    /**
     * Resolve a single track whose id may already be known.
     *
     * The CSV importer hands us `Song` rows with the id field populated when the export
     * named one, and blank when it did not. This decides which path to take and returns the
     * authoritative [SongItem], or null when nothing matched confidently enough to use.
     *
     * Exists as a single entry point so the "trust an id, otherwise score a search" rule is
     * not reimplemented at each call site — it was previously not implemented at all, which
     * is what made every import go through a blind first-result search.
     */
    suspend fun resolveForImport(
        song: Song,
        query: String,
    ): SongItem? {
        val existingId = song.song.id.takeIf { it.isNotBlank() }
        if (existingId != null) {
            val fetched = fetchByVideoId(existingId)
            if (fetched != null) return fetched
        }

        val guess =
            ImportedTrack(
                title = song.song.title,
                artists = song.artists.map { it.name },
            )

        val items =
            YouTube
                .search(query, YouTube.SearchFilter.FILTER_SONG)
                .getOrNull()
                ?.items
                ?.filterIsInstance<SongItem>()
                ?.distinctBy { it.id }
                .orEmpty()

        if (items.isEmpty()) return null

        // Keep the items so the chosen candidate maps straight back to real metadata —
        // searching twice would double the request count for every imported track.
        val byId = items.associateBy { it.id }
        val candidates =
            items.map { item ->
                TrackMatcher.Candidate(
                    id = item.id,
                    title = item.title,
                    artists = item.artists.map { it.name },
                    durationSec = item.duration,
                )
            }

        val chosenId =
            when (val match = TrackMatcher.pick(guess, candidates)) {
                is TrackMatcher.Match.Found -> match.id
                // Ambiguous: do NOT guess. Leaving the row out is better than inserting a
                // cover or a live version the user never asked for.
                else -> return null
            }

        return byId[chosenId]?.also {
            Timber.tag("PlaylistImport").d("Matched '${song.song.title}' -> ${it.title}")
        }
}
}
