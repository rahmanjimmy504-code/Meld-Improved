/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The `.meld` playlist interchange format, version 1.
 *
 * A `.meld` file is self-contained: it carries every identifier the app knows for a track
 * (YouTube video id, Spotify URI, Qobuz id, ISRC), the user's manual matching decisions, and
 * any per-track playback trim. That makes it portable across installs and between users,
 * which no existing export does — CSV throws the identifiers away and M3U only keeps a
 * YouTube id.
 *
 * Unknown fields are *not* rejected: a newer Meld writing extra keys must still be readable
 * by an older build, so the parser ignores what it does not recognise and only refuses a
 * genuinely different [MeldPlaylist.FORMAT] tag or a newer major [MeldPlaylist.VERSION].
 */
@Serializable
data class MeldPlaylist(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val metadata: MeldMetadata,
    val tracks: List<MeldTrack> = emptyList(),
) {
    companion object {
        const val FORMAT = "meld-playlist"

        /**
         * Bumped only for a change an older build cannot read. Additive fields do not bump
         * it — that is what lets an old app open a new file.
         */
        const val VERSION = 1

        /** Refuse anything newer; older versions are read as-is. */
        const val MAX_SUPPORTED_VERSION = 1
    }
}

@Serializable
data class MeldMetadata(
    val title: String,
    val description: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("cover_art_url") val coverArtUrl: String? = null,
    @SerialName("track_count") val trackCount: Int = 0,
)

@Serializable
data class MeldTrack(
    val position: Int,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val identifiers: MeldIdentifiers = MeldIdentifiers(),
    @SerialName("resolution_hints") val resolutionHints: MeldResolutionHints = MeldResolutionHints(),
)

@Serializable
data class MeldIdentifiers(
    val isrc: String? = null,
    @SerialName("spotify_uri") val spotifyUri: String? = null,
    @SerialName("qobuz_track_id") val qobuzTrackId: Long? = null,
    @SerialName("youtube_video_id") val youtubeVideoId: String? = null,
)

@Serializable
data class MeldResolutionHints(
    /** When true, [MeldTrack.identifiers]' YouTube id is authoritative and must never be re-matched. */
    @SerialName("is_manual_override") val isManualOverride: Boolean = false,
    /** "qobuz" | "youtube" | null. A preference, not a guarantee — see the importer. */
    @SerialName("preferred_source") val preferredSource: String? = null,
    @SerialName("start_offset_ms") val startOffsetMs: Long = 0,
    /** Exclusive end, or null to play to the natural end. */
    @SerialName("end_offset_ms") val endOffsetMs: Long? = null,
)

/** Thrown when a file is not a `.meld` playlist, or is from an unsupported future version. */
class MeldFormatException(message: String) : Exception(message)

/**
 * JSON (de)serialisation for [MeldPlaylist].
 *
 * `ignoreUnknownKeys` for forward compatibility; `isLenient = false` so malformed input is
 * reported rather than silently coerced into a half-empty playlist.
 */
object MeldPlaylistCodec {
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = false
            encodeDefaults = true
            prettyPrint = true
        }

    private val compactJson =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

    fun encode(playlist: MeldPlaylist): String = json.encodeToString(MeldPlaylist.serializer(), playlist)

    /** Single-line form used for the deeplink payload, where whitespace is pure overhead. */
    fun encodeCompact(playlist: MeldPlaylist): String =
        compactJson.encodeToString(MeldPlaylist.serializer(), playlist)

    /**
     * Parse and validate.
     *
     * @throws MeldFormatException when the document is not a `.meld` playlist, or its version
     * is newer than this build understands. A JSON syntax error propagates from kotlinx as a
     * [kotlinx.serialization.SerializationException]; callers treat both as "not importable".
     */
    fun decode(text: String): MeldPlaylist {
        val parsed = json.decodeFromString(MeldPlaylist.serializer(), text)
        if (parsed.format != MeldPlaylist.FORMAT) {
            throw MeldFormatException(
                "Not a Meld playlist: expected format \"${MeldPlaylist.FORMAT}\", found \"${parsed.format}\"",
            )
        }
        if (parsed.version > MeldPlaylist.MAX_SUPPORTED_VERSION) {
            throw MeldFormatException(
                "This playlist was written by a newer version of Meld " +
                    "(format version ${parsed.version}, this build reads up to " +
                    "${MeldPlaylist.MAX_SUPPORTED_VERSION}). Update the app to import it.",
            )
        }
        return parsed
    }

    /**
     * Cheap pre-checks before handing a file to the full parser.
     *
     * Used by the intent handler to ignore files that merely arrive with a `.meld` extension
     * but are not ours — better to show "not a Meld playlist" than a JSON stack trace.
     */
    fun looksLikeMeldPlaylist(text: String): Boolean {
        val head = text.take(2048)
        return head.contains("\"${MeldPlaylist.FORMAT}\"") || head.contains("\"format\"")
    }
}
