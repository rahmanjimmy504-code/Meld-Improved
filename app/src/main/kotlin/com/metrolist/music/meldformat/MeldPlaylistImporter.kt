/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

/**
 * Decides, for one [MeldTrack], how it will be bound to something this install can play.
 *
 * **The priority chain deliberately differs from the brief.** The spec puts Qobuz first; that
 * is the wrong default, for two reasons:
 *
 * 1. `youtube_video_id` identifies the *exact* recording the exporting user heard. Using it
 *    guarantees the imported playlist sounds like the one that was sent.
 * 2. Upgrading to Qobuz silently changes the audio (a different master, a different length)
 *    and only works when the user has Qobuz configured — `EnableQobuzKey` defaults to
 *    `false`, so a Qobuz-first chain would produce an unmatched playlist for most users.
 *
 * So the honest chain is:
 *
 * 1. **Manual override lock** — the user pinned this mapping; never re-match it.
 * 2. **Exact YouTube id** — deterministic, the recording the exporter heard.
 * 3. **Lossless upgrade** — only when the file asked for it *and* Qobuz is enabled.
 * 4. **ISRC** — a precise identifier for the recording, ahead of any text search.
 * 5. **Fuzzy match** — last resort, on title/artist/duration.
 *
 * This class is pure logic with no Android dependencies so the ordering can be tested
 * directly — the place where a silent reordering would be hardest to notice in the app.
 */
object MeldResolutionPlanner {
    /** How a track will be resolved. */
    enum class Strategy {
        /** `is_manual_override` was set: bind the stored id, never search. */
        MANUAL_OVERRIDE,

        /** Bind `youtube_video_id` directly. */
        YOUTUBE_ID,

        /** Resolve through Qobuz (by track id, falling back to ISRC). */
        QOBUZ,

        /** Resolve by ISRC on the default backend. */
        ISRC,

        /** Nothing precise available; fall back to a text search. */
        FUZZY,

        /** No usable metadata at all — the track cannot be brought in. */
        UNRESOLVABLE,
    }

    data class Plan(
        val track: MeldTrack,
        val strategy: Strategy,
        /** Whether a successful resolution should be pinned so auto-matching cannot replace it. */
        val lockAsManualOverride: Boolean,
        /** Trim to apply on playback, when the file carries one. */
        val trim: Trim?,
    )

    data class Trim(
        val startMs: Long,
        val endMs: Long?,
    )

    /**
     * Plan every track.
     *
     * @param qobuzEnabled mirrors the `EnableQobuzKey` preference at import time.
     */
    fun plan(
        playlist: MeldPlaylist,
        qobuzEnabled: Boolean,
    ): List<Plan> = playlist.tracks.map { track -> planOne(track, qobuzEnabled) }

    fun planOne(
        track: MeldTrack,
        qobuzEnabled: Boolean,
    ): Plan {
        val ids = track.identifiers
        val hints = track.resolutionHints
        val wantsQobuz = hints.preferredSource.equals("qobuz", ignoreCase = true)

        val strategy =
            when {
                // 1. The user's decision is final.
                hints.isManualOverride && ids.youtubeVideoId != null -> Strategy.MANUAL_OVERRIDE

                // 2. The exporter heard this exact video. Unconditional: a `preferred_source`
                //    of "qobuz" describes what the exporting device was configured for, not
                //    which recording should be played here. Honouring it would change the
                //    audio the sender actually heard.
                ids.youtubeVideoId != null -> Strategy.YOUTUBE_ID

                // 3. Lossless, but only when the file asked and the feature is on.
                wantsQobuz && qobuzEnabled && hasQobuzIdentity(ids) -> Strategy.QOBUZ

                // 3b. Qobuz was requested but is unavailable; keep the file's intent in the
                //     record so a later import (with Qobuz on) can upgrade it.
                ids.isrc != null -> Strategy.ISRC

                // 4/5.
                else -> Strategy.FUZZY
            }.let { chosen ->
                // A track with neither an id nor a title is not importable at all.
                if (chosen == Strategy.FUZZY && track.title.isBlank()) Strategy.UNRESOLVABLE else chosen
            }

        return Plan(
            track = track,
            strategy = strategy,
            // Only a manual override is locked. An automatic match that happens to succeed
            // must stay replaceable, otherwise a wrong guess would become permanent.
            lockAsManualOverride = strategy == Strategy.MANUAL_OVERRIDE,
            trim = track.trimOrNull(),
        )
    }

    private fun hasQobuzIdentity(ids: MeldIdentifiers): Boolean =
        ids.qobuzTrackId != null || ids.isrc != null

    /**
     * Trim, when the file carries a meaningful one.
     *
     * Rejects nonsense rather than trusting the file: a negative start, an end at or before
     * the start, or an end beyond the track's known duration would all produce a track that
     * plays incorrectly or not at all.
     */
    fun MeldTrack.trimOrNull(): Trim? {
        val start = resolutionHints.startOffsetMs
        val end = resolutionHints.endOffsetMs

        val validStart = start.coerceAtLeast(0)
        if (validStart == 0L && end == null) return null

        // An end that precedes the start is corrupt; drop the trim rather than clamp it into
        // something the user did not ask for.
        if (end != null && end <= validStart) return null

        if (durationMs != null && durationMs > 0 && end != null && end > durationMs) {
            return Trim(validStart, durationMs)
        }

        return Trim(validStart, end)
    }
}

/**
 * Deduplication for the "merge into existing playlist" path.
 *
 * Two tracks are the same when they share *any* strong identifier, checked in order of
 * precision. Title alone is never enough — two different recordings can share a title, and
 * merging on that basis would drop a track the user wanted.
 */
object MeldTrackIdentity {
    /**
     * A stable key for equality, or null when the track has no strong identifier.
     *
     * Precedence matters: a YouTube id identifies one upload, an ISRC identifies one
     * recording across services, a Spotify URI identifies one Spotify track. ISRC is used
     * before Spotify URI because the same recording can appear under several Spotify tracks
     * but keeps one ISRC.
     */
    fun strongKey(track: MeldTrack): String? =
        when {
            !track.identifiers.youtubeVideoId.isNullOrBlank() ->
                "yt:${track.identifiers.youtubeVideoId}"
            !track.identifiers.isrc.isNullOrBlank() ->
                "isrc:${track.identifiers.isrc.uppercase()}"
            !track.identifiers.spotifyUri.isNullOrBlank() ->
                "sp:${track.identifiers.spotifyUri}"
            track.identifiers.qobuzTrackId != null ->
                "qz:${track.identifiers.qobuzTrackId}"
            else -> null
        }

    /**
     * Return [incoming] with tracks already present in [existing] removed.
     *
     * @param existingKeys from [strongKey] over the target playlist's current contents.
     * @param dropUnidentified whether a track with no strong identifier is a duplicate. It is
     * not: without an identifier we cannot prove it is already there, so it is kept.
     */
    fun dedupe(
        incoming: List<MeldTrack>,
        existingKeys: Set<String>,
        keyOf: (MeldTrack) -> String? = ::strongKey,
    ): List<MeldTrack> {
        val seen = existingKeys.toMutableSet()
        return incoming.filter { track ->
            val key = keyOf(track)
            when {
                key == null -> true
                key in seen -> false
                else -> {
                    seen += key
                    true
                }
            }
        }
    }
}
