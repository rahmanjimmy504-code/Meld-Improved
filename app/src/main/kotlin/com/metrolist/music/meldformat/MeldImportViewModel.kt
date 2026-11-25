/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import com.metrolist.music.constants.EnableQobuzKey
import com.metrolist.music.constants.QobuzMatchOverridesKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.QobuzMatchEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SpotifyMatchEntity
import com.metrolist.music.qobuz.QobuzMatchOverride
import com.metrolist.music.qobuz.QobuzMatchOverrides
import com.metrolist.music.utils.ImportedTrack
import com.metrolist.music.utils.PlaylistImportResolver
import com.metrolist.music.utils.dataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import timber.log.Timber

/**
 * Materialises a planned `.meld` import into the database.
 *
 * Split into a [prepare] step (read-only: plan, count, detect duplicates) and an [apply]
 * step (writes), so the confirmation dialog shows real numbers before anything is persisted
 * and the user can back out with no side effects.
 */
@HiltViewModel
class MeldImportViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val database: MusicDatabase,
    ) : ViewModel() {
        /** Result of the read-only half of an import. */
        data class Prepared(
            val playlist: MeldPlaylist,
            val plans: List<MeldResolutionPlanner.Plan>,
            val summary: MeldImportSummary,
        )

        /**
         * Resolve a playlist into a plan and a summary, without writing anything.
         *
         * @param targetPlaylistId when merging, used to count duplicates up front.
         */
        suspend fun prepare(
            playlist: MeldPlaylist,
            targetPlaylistId: String? = null,
        ): Prepared {
            val qobuzEnabled = context.dataStore.data.first()[EnableQobuzKey] ?: false
            val plans = MeldResolutionPlanner.plan(playlist, qobuzEnabled)

            val alreadyInTarget =
                if (targetPlaylistId == null) {
                    0
                } else {
                    val existing = existingKeys(targetPlaylistId)
                    playlist.tracks.size -
                        MeldTrackIdentity.dedupe(playlist.tracks, existing).size
                }

            return Prepared(playlist, plans, playlist.summarise(plans, alreadyInTarget))
        }

        /** A playlist that an import can be merged into. */
        data class Target(
            val id: String,
            val name: String,
            val songCount: Int,
        )

        /**
         * Editable local playlists, for the merge picker.
         *
         * Only local ones: a YouTube-synced playlist would have the imported tracks pushed
         * back to the server on the next sync, which is not what "merge into my playlist"
         * means to someone importing a file.
         */
        suspend fun mergeTargets(): List<Target> =
            database
                .playlistsByNameAsc()
                .first()
                .filter { it.playlist.isEditable && it.playlist.isLocal }
                .map { Target(it.playlist.id, it.playlist.name, it.songCount) }

        /** Strong identifiers already present in [playlistId], for deduplication. */
        suspend fun existingKeys(playlistId: String): Set<String> {
            val songs = database.playlistSongs(playlistId).first().map { it.song }
            if (songs.isEmpty()) return emptySet()

            // Reverse Spotify lookups are batched for the same reason as the export: one
            // query, not one per track.
            val spotifyByYouTubeId =
                runCatching {
                    database.getSpotifyMatchesByYouTubeIds(songs.map { it.id }).associateBy { it.youtubeId }
                }.getOrDefault(emptyMap())

            val qobuzOverrides =
                runCatching {
                    QobuzMatchOverrides.decode(context.dataStore.data.first()[QobuzMatchOverridesKey])
                }.getOrDefault(emptyMap())

            // Song wraps SongEntity, so the ISRC — like every other column — is one hop in.
            return songs.flatMapTo(mutableSetOf<String>()) { song ->
                // Same precedence as MeldTrackIdentity.strongKey, so both sides of the
                // comparison agree on which identifier identifies a track.
                listOfNotNull(
                    "yt:${song.id}",
                    song.song.isrc?.takeIf { it.isNotBlank() }?.let { "isrc:${it.uppercase()}" },
                    spotifyByYouTubeId[song.id]?.spotifyId?.let { "sp:$it" },
                    qobuzOverrides[song.id]?.qobuzTrackId?.let { "qz:$it" },
                )
            }
        }

        /**
         * Write the import.
         *
         * Chord: the writes are deliberately *not* in one Room transaction. A playlist can
         * span hundreds of tracks with network resolution in between, and holding a write
         * transaction across that would block the database for the duration. Each track is
         * independent, so a partial import is coherent — the rows that made it are complete.
         *
         * @return the number of tracks written.
         */
        suspend fun performImport(
            prepared: Prepared,
            mode: Mode,
            targetPlaylistId: String? = null,
        ): Int {
            val playlistId =
                when (mode) {
                    Mode.AS_NEW -> createPlaylist(prepared.playlist.metadata).also { lastCreatedPlaylistId = it }
                    Mode.MERGE -> targetPlaylistId ?: error("Merge needs a target playlist")
                }

            // Deduplicate against what is already in the target. Re-read here rather than
            // trusting the prepare-time count: the playlist can change while the dialog is
            // open, and inserting a duplicate is worse than a slightly stale summary.
            // Keep plans paired with their tracks through the filter, rather than looking them
            // up again by `position` — positions come from the file and need not be unique.
            val keptKeys: Set<String>? =
                if (mode == Mode.MERGE) {
                    MeldTrackIdentity
                        .dedupe(prepared.playlist.tracks, existingKeys(playlistId))
                        .mapNotNull { MeldTrackIdentity.strongKey(it) }
                        .toSet()
                } else {
                    null
                }

            val plans =
                prepared.plans.filter { plan ->
                    // A track with no strong key is always kept: dedupe cannot prove it is
                    // already present, and dropping it would lose a song the user wanted.
                    keptKeys == null || plan.track.let { MeldTrackIdentity.strongKey(it) }?.let { it in keptKeys } != false
                }

            val added = writeTracks(playlistId, plans)
            MeldTrims.putAll(context, added.trims)
            return added.count
        }

        /** The id created by the last [performImport] in AS_NEW mode, for the UI's confirmation. */
        var lastCreatedPlaylistId: String? = null
            private set

        enum class Mode { AS_NEW, MERGE }

        private data class Written(
            val count: Int,
            val trims: Map<String, MeldTrims.Trim>,
        )

        /**
         * Create the target playlist and return its id.
         *
         * `PlaylistEntity` generates its primary key in its own constructor (the DAO's
         * insert returns `Unit`), so the id is known without a round-trip to the database.
         */
        private suspend fun createPlaylist(metadata: MeldMetadata): String {
            val entity =
                PlaylistEntity(
                    name = metadata.title.ifBlank { "Imported playlist" },
                    isLocal = true,
                    thumbnailUrl = metadata.coverArtUrl,
                )
            database.insert(entity)
            return entity.id
        }

        private suspend fun writeTracks(
            playlistId: String,
            plans: List<MeldResolutionPlanner.Plan>,
        ): Written {
            val startPosition = database.playlistSongs(playlistId).first().size
            var position = startPosition
            var written = 0
            val trims = mutableMapOf<String, MeldTrims.Trim>()
            val qobuzOverrides = mutableMapOf<String, QobuzMatchOverride>()

            // Search is the only step that needs the network, and the resolver batches it with
            // bounded concurrency. Doing it first, for every track that needs it, keeps the
            // database writes that follow quick and sequential.
            //
            // Keyed by index rather than by `position`: positions come from the file, and a
            // malformed one could repeat, which would silently hand two tracks the same id.
            val toSearch = plans.withIndex().filter { needsSearch(it.value) }
            val resolved = resolveSearched(toSearch.map { it.value.track }, onProgress = { _, _ -> })
            val searchedIds = toSearch.mapNotNull { (index, _) -> resolved[index]?.let { index to it } }.toMap()

            plans.forEachIndexed { planIndex, plan ->
                val mediaId =
                    resolveOne(plan, qobuzOverrides, searchedIds[planIndex])
                        ?: return@forEachIndexed

                database.insert(
                    PlaylistSongMap(
                        playlistId = playlistId,
                        songId = mediaId,
                        position = position,
                    ),
                )
                position++
                written++

                plan.trim?.let { trims[mediaId] = MeldTrims.Trim(it.startMs, it.endMs) }

                // A manual override is the user's decision; pin it so the automatic matcher
                // cannot replace it on the next sync.
                if (plan.lockAsManualOverride) {
                    pinManualOverride(plan, mediaId)
                }
            }

            if (qobuzOverrides.isNotEmpty()) {
                persistQobuzOverrides(qobuzOverrides)
            }

            return Written(written, trims)
        }

        /**
         * Turn one plan into the media id of a song row, creating the row if needed.
         *
         * Returns null when the track cannot be resolved; the caller skips it, which is why
         * the summary reports unresolvable counts.
         */
        private suspend fun resolveOne(
            plan: MeldResolutionPlanner.Plan,
            qobuzOverrides: MutableMap<String, QobuzMatchOverride>,
            searchedId: String?,
        ): String? {
            val track = plan.track

            // Whatever the strategy, a track resolved by search only needs its row written.
            // Must be a suspend local: the usual `let` lambda is not a coroutine context.
            suspend fun fromSearch(): String? = searchedId?.let { ensureSong(it, track) }

            return when (plan.strategy) {
                MeldResolutionPlanner.Strategy.MANUAL_OVERRIDE,
                MeldResolutionPlanner.Strategy.YOUTUBE_ID,
                -> ensureSong(track.identifiers.youtubeVideoId!!, track)

                MeldResolutionPlanner.Strategy.QOBUZ -> {
                    val trackId = track.identifiers.qobuzTrackId
                    if (trackId == null) {
                        // Qobuz was requested but only an ISRC survived; import on YouTube and
                        // keep the ISRC on the row so playback can upgrade later.
                        fromSearch()
                    } else {
                        val mediaId = ensureQobuzSong(trackId, track)
                        qobuzOverrides[mediaId] =
                            QobuzMatchOverride(
                                qobuzTrackId = trackId.toString(),
                                label = listOfNotNull(track.title, track.artist).joinToString(" - "),
                            )
                        mediaId
                    }
                }

                MeldResolutionPlanner.Strategy.ISRC,
                MeldResolutionPlanner.Strategy.FUZZY,
                -> fromSearch()

                MeldResolutionPlanner.Strategy.UNRESOLVABLE -> null
            }
        }

        /**
         * Whether a planned track will need the network.
         *
         * Asks the plan rather than re-deriving the rules: the strategies that resolve without
         * a search are exactly the ones the planner already chose, so there is one definition
         * of the priority chain and no second copy to drift out of step with it.
         */
        private fun needsSearch(plan: MeldResolutionPlanner.Plan): Boolean =
            when (plan.strategy) {
                MeldResolutionPlanner.Strategy.MANUAL_OVERRIDE,
                MeldResolutionPlanner.Strategy.YOUTUBE_ID,
                MeldResolutionPlanner.Strategy.UNRESOLVABLE,
                -> false

                MeldResolutionPlanner.Strategy.QOBUZ -> plan.track.identifiers.qobuzTrackId == null
                MeldResolutionPlanner.Strategy.ISRC,
                MeldResolutionPlanner.Strategy.FUZZY,
                -> true
            }

        /** Bind a known media id, inserting a minimal row if this install has never seen it. */
        private suspend fun ensureSong(
            mediaId: String,
            track: MeldTrack,
        ): String {
            database.insert(
                SongEntity(
                    id = mediaId,
                    title = track.title,
                    duration = ((track.durationMs ?: 0L) / 1000).toInt(),
                    albumName = track.album,
                    isrc = track.identifiers.isrc,
                ),
            )
            // The insert is IGNORE, so an existing row keeps its richer metadata; only the
            // ISRC is backfilled when it was missing.
            if (track.identifiers.isrc != null && database.getSongIsrc(mediaId).isNullOrBlank()) {
                database.setSongIsrc(mediaId, track.identifiers.isrc)
            }
            return mediaId
        }

        /** A Qobuz-native track: media id is `qobuz:track:<id>` in this app's convention. */
        private suspend fun ensureQobuzSong(
            qobuzTrackId: Long,
            track: MeldTrack,
        ): String {
            val mediaId = "qobuz:track:$qobuzTrackId"
            ensureSong(mediaId, track)
            database.upsertQobuzMatch(
                QobuzMatchEntity(
                    youtubeId = mediaId,
                    qobuzTrackId = qobuzTrackId.toString(),
                ),
            )
            return mediaId
        }

        /**
         * Resolve every track that needs a search, in one batched pass.
         *
         * Deliberately delegated to [PlaylistImportResolver] rather than searching here. It
         * already does the two things this needs and that a naive `search().firstOrNull()`
         * gets wrong: it fetches an exact video id directly instead of searching for it, and
         * it scores search results with [TrackMatcher] instead of trusting relevance ranking.
         * Duplicating any of that would give the same file two different answers depending on
         * which importer opened it.
         *
         * Returns a map from the track's index in [tracks] to its resolved video id.
         */
        private suspend fun resolveSearched(
            tracks: List<MeldTrack>,
            onProgress: (completed: Int, total: Int) -> Unit,
        ): Map<Int, String> {
            if (tracks.isEmpty()) return emptyMap()

            val imported =
                tracks.map { track ->
                    ImportedTrack(
                        videoId = track.identifiers.youtubeVideoId,
                        isrc = track.identifiers.isrc,
                        title = track.title,
                        artists = artistsOf(track),
                        album = track.album,
                        durationSec = track.durationMs?.let { (it / 1000).toInt() },
                    )
                }

            val result =
                runCatching {
                    PlaylistImportResolver()
                        .resolve(imported) { done, total, _ -> onProgress(done, total) }
                }.onFailure { Timber.tag(TAG).w(it, "Search resolution failed") }
                    .getOrNull() ?: return emptyMap()

            // The resolver preserves input order, so the lists line up index for index.
            return result.outcomes
                .mapIndexedNotNull { index, outcome -> outcome.videoId?.let { index to it } }
                .toMap()
        }

        /**
         * Split a `.meld` artist string back into names.
         *
         * The exporter joins multiple artists with ", ", which is also how the CSV importers
         * split them — so this matches what TrackMatcher expects to score against.
         */
        private fun artistsOf(track: MeldTrack): List<String> =
            track.artist
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

        private suspend fun pinManualOverride(
            plan: MeldResolutionPlanner.Plan,
            mediaId: String,
        ) {
            val spotifyUri = plan.track.identifiers.spotifyUri ?: return
            database.upsertSpotifyMatch(
                SpotifyMatchEntity(
                    spotifyId = spotifyUri.substringAfterLast(':'),
                    youtubeId = mediaId,
                    title = plan.track.title,
                    artist = plan.track.artist.orEmpty(),
                    matchScore = 1.0,
                    isManualOverride = true,
                ),
            )
        }

        private suspend fun persistQobuzOverrides(overrides: Map<String, QobuzMatchOverride>) {
            context.dataStore.edit { prefs ->
                val merged =
                    QobuzMatchOverrides.decode(prefs[QobuzMatchOverridesKey]).toMutableMap()
                merged.putAll(overrides)
                prefs[QobuzMatchOverridesKey] = QobuzMatchOverrides.encode(merged)
            }
        }

        private companion object {
            const val TAG = "MeldImport"
        }
    }
