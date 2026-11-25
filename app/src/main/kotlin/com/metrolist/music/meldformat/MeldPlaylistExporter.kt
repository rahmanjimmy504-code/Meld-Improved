/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.Context
import com.metrolist.music.constants.QobuzMatchOverridesKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistSong
import com.metrolist.music.qobuz.QobuzMatchOverrides
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Aggregates one playlist, with every identifier it can find, into a [MeldPlaylist].
 *
 * Where each identifier comes from — none of it is stored per-playlist, so it has to be
 * assembled from three places:
 *
 * | Field | Source |
 * |---|---|
 * | `youtube_video_id` | `SongEntity.id` — a YouTube id is the primary key |
 * | `isrc` | `SongEntity.isrc` (column exists; often null, filled lazily by providers) |
 * | `spotify_uri` | `spotify_match` table, reverse lookup by YouTube id |
 * | `qobuz_track_id` | DataStore `qobuzMatchOverrides` map, keyed by media id |
 * | `is_manual_override` | `SpotifyMatchEntity.isManualOverride` **or** presence of a Qobuz override |
 *
 * The manual-override flag is the odd one out: Spotify's lives in Room, Qobuz's has no flag
 * at all and is expressed by the existence of an override entry. A track is "manually
 * resolved" if either says so, because in both cases the user's choice must survive import.
 */
object MeldPlaylistExporter {
    /**
     * Build the document for [songs] in playlist order.
     *
     * One Spotify lookup for the whole playlist rather than one per track — the DAO exposes
     * a batched `getSpotifyMatchesByYouTubeIds`, and a 500-track playlist would otherwise
     * issue 500 queries on the UI thread's coroutine.
     */
    suspend fun build(
        context: Context,
        database: MusicDatabase,
        title: String,
        description: String?,
        coverArtUrl: String?,
        songs: List<PlaylistSong>,
    ): MeldPlaylist {
        val youtubeIds = songs.map { it.song.song.id }

        val spotifyByYouTubeId =
            runCatching { database.getSpotifyMatchesByYouTubeIds(youtubeIds).associateBy { it.youtubeId } }
                .onFailure { Timber.tag(TAG).w(it, "Could not read Spotify matches; exporting without them") }
                .getOrDefault(emptyMap())

        val qobuzOverrides =
            runCatching {
                QobuzMatchOverrides.decode(context.dataStore.data.first()[QobuzMatchOverridesKey])
            }
                .onFailure { Timber.tag(TAG).w(it, "Could not read Qobuz overrides; exporting without them") }
                .getOrDefault(mutableMapOf())

        val tracks =
            songs.mapIndexed { index, playlistSong ->
                val song = playlistSong.song.song
                val youtubeId = song.id.takeIf { it.isNotBlank() }
                val spotifyMatch = youtubeId?.let { spotifyByYouTubeId[it] }
                val qobuzOverride =
                    youtubeId?.let { qobuzOverrides[it] }
                        ?: qobuzOverrides["qobuz:track:${song.id}"]

                val qobuzTrackId =
                    qobuzOverride?.qobuzTrackId?.toLongOrNull()
                        ?: song.id.takeIf { it.startsWith("qobuz:") }?.substringAfterLast(':')?.toLongOrNull()

                MeldTrack(
                    // 1-based, matching the schema.
                    position = index + 1,
                    title = song.title,
                    artist =
                        playlistSong.song.artists
                            .joinToString(", ") { it.name }
                            .takeIf { it.isNotBlank() },
                    album = playlistSong.song.album?.title?.takeIf { it.isNotBlank() },
                    durationMs = song.duration.takeIf { it > 0 }?.toLong()?.times(1000),
                    identifiers =
                        MeldIdentifiers(
                            isrc = song.isrc?.takeIf { it.isNotBlank() },
                            spotifyUri =
                                spotifyMatch?.spotifyId?.let { id ->
                                    if (id.startsWith("spotify:")) id else "spotify:track:$id"
                                },
                            qobuzTrackId = qobuzTrackId,
                            youtubeVideoId = youtubeId,
                        ),
                    resolutionHints =
                        MeldResolutionHints(
                            // Either store can hold the user's decision; both must travel.
                            isManualOverride = (spotifyMatch?.isManualOverride == true) || qobuzOverride != null,
                            preferredSource =
                                when {
                                    qobuzOverride != null -> "qobuz"
                                    spotifyMatch?.isManualOverride == true -> "youtube"
                                    else -> null
                                },
                            // Trims are not persisted yet (see MeldPlaylistImporter notes); a
                            // fresh export always carries the natural start and open end.
                            startOffsetMs = 0,
                            endOffsetMs = null,
                        ),
                )
            }

        return MeldPlaylist(
            metadata =
                MeldMetadata(
                    title = title,
                    description = description?.takeIf { it.isNotBlank() },
                    createdAt = isoTimestamp(),
                    coverArtUrl = coverArtUrl,
                    trackCount = tracks.size,
                ),
            tracks = tracks,
        )
    }

    /** Build directly from [MeldTrack]s, for re-encoding a playlist that was just imported. */
    fun rebuild(
        title: String,
        description: String?,
        tracks: List<MeldTrack>,
    ): MeldPlaylist =
        MeldPlaylist(
            metadata =
                MeldMetadata(
                    title = title,
                    description = description,
                    createdAt = isoTimestamp(),
                    coverArtUrl = null,
                    trackCount = tracks.size,
                ),
            tracks = tracks,
        )

    /** Sanitise a playlist name into a filename that survives every sharing target. */
    fun fileName(title: String): String {
        val safe =
            title
                .replace(Regex("[^A-Za-z0-9 _.-]"), "_")
                .replace(Regex("\\s+"), "_")
                .trim('_', '.')
                .take(60)
                .ifBlank { "playlist" }
        return "$safe.meld"
    }

    private fun isoTimestamp(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

    private const val TAG = "MeldExport"
}
