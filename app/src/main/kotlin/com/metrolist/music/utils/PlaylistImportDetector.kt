/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

/**
 * Detects which service exported a playlist file, and where its useful columns live.
 *
 * The existing CSV importer in [com.metrolist.music.viewmodels.BackupRestoreViewModel] asked
 * the user to pick a title column and an artist column by hand, and although
 * `CsvImportState` carries a `urlColumnIndex` it never read that column — so a export that
 * already named an exact YouTube video was resolved by fuzzy "artist + title" search
 * instead. Every unmatched row became a *different* song or nothing at all.
 *
 * This class does the recognising, so the importer can use a direct video id when the file
 * provides one and fall back to search only when it genuinely has to.
 *
 * Everything here is pure string handling, so it is unit-tested without Android.
 */

/** Services whose exports we recognise. */
enum class PlaylistSource(
    val displayName: String,
) {
    YOUTUBE_MUSIC("YouTube Music"),
    SPOTIFY("Spotify"),
    APPLE_MUSIC("Apple Music"),
    TIDAL("Tidal"),
    DEEZER("Deezer"),
    SOUNDCLOUD("SoundCloud"),
    MELD("Meld"),
    GENERIC("Generic CSV"),
}

/** A single row of a playlist export, already mapped to fields we understand. */
data class ImportedTrack(
    /** Exact YouTube video id, when the export named one. Skips the search entirely. */
    val videoId: String? = null,
    /** Exact ISRC, when present. Lets the matcher find the *right* recording, not a cover. */
    val isrc: String? = null,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    /** Seconds, when the export carries a duration. Used to reject wrong-length matches. */
    val durationSec: Int? = null,
)

/**
 * The result of recognising a file: which service, and for each field the column index that
 * holds it (`-1` when the export has no such column).
 */
data class PlaylistLayout(
    val source: PlaylistSource,
    val titleColumn: Int = -1,
    val artistColumn: Int = -1,
    val albumColumn: Int = -1,
    val videoIdColumn: Int = -1,
    val isrcColumn: Int = -1,
    val durationColumn: Int = -1,
    val urlColumn: Int = -1,
    val hasHeader: Boolean = true,
) {
    /** True when the file names exact video ids, so most rows need no search at all. */
    val hasDirectIds: Boolean get() = videoIdColumn >= 0 || urlColumn >= 0

    /** True when we at least know how to read a title and an artist. */
    val isUsable: Boolean get() = titleColumn >= 0 && artistColumn >= 0
}

object PlaylistImportDetector {
    /**
     * Header aliases, lowercased and stripped of punctuation/whitespace.
     *
     * Service exports differ enough that matching whole headers is hopeless: Spotify ships
     * `Track Name` and `Artist Name(s)`, Apple ships `Title` and `Artist`, YouTube Music's
     * takeout ships `Song title` and `Artist name(s)`. Matching normalised substrings covers
     * all of them without a per-service table.
     */
    private val titleAliases =
        listOf(
            "songtitle", "trackname", "title", "track", "song", "name",
        )
    private val artistAliases =
        listOf(
            "artistname", "artistnames", "artist", "artists", "albumartist", "creator",
        )
    private val albumAliases = listOf("albumname", "album", "release")
    private val isrcAliases = listOf("isrc")
    private val durationAliases =
        listOf(
            "durationms", "duration", "length", "totaltime", "time",
        )
    private val videoIdAliases = listOf("videoid", "youtubeid", "ytvideoid", "trackid", "id")
    private val urlAliases =
        listOf(
            "url", "link", "spotifyurl", "trackurl", "weburl", "shareurl",
        )

    /**
     * Recognise a service from its header line.
     *
     * Deliberately conservative: we look for the columns that only that service ships, so a
     * generic CSV with a `Title,Artist` header is not mislabelled as Spotify.
     */
    fun detectSource(header: List<String>): PlaylistSource {
        val normalised = header.map(::normalise)
        val joined = normalised.joinToString("|")

        return when {
            // Meld's own exporter writes a "YouTube Video ID" column.
            normalised.any { it == "youtubevideoid" } -> PlaylistSource.MELD
            // Spotify: "Track URI" / "Artist URIs" / "Added At" are unique to its export.
            normalised.any { it == "trackuri" } || joined.contains("artisturis") -> PlaylistSource.SPOTIFY
            // Apple Music: "Track ID", "Genre", "Disc Number", "Track Count".
            normalised.any { it == "trackid" } && normalised.any { it == "discnumber" } ->
                PlaylistSource.APPLE_MUSIC
            // Tidal: "Track ID" plus "ISRC".
            normalised.any { it == "isrc" } -> PlaylistSource.TIDAL
            // YouTube Music takeout: "Song title" + "Video ID" headers.
            normalised.any { it == "videoid" } -> PlaylistSource.YOUTUBE_MUSIC
            // Deezer: "Track ID" + "Duration" but no ISRC/disc.
            normalised.any { it == "trackid" } -> PlaylistSource.DEEZER
            // SoundCloud exports "Title" + "Description" + "Genre".
            normalised.contains("description") && normalised.contains("title") -> PlaylistSource.SOUNDCLOUD
            else -> PlaylistSource.GENERIC
        }
    }

    /**
     * Work out where each field lives.
     *
     * Column order is never assumed — Spotify puts the artist after the title, Apple puts it
     * first, and both have shipped different orders across export versions.
     */
    fun detectLayout(header: List<String>): PlaylistLayout {
        val normalised = header.map(::normalise)

        fun find(aliases: List<String>): Int {
            // Exact matches first, so "album" never wins over "albumname" for the album column.
            aliases.forEach { alias ->
                val exact = normalised.indexOf(alias)
                if (exact >= 0) return exact
            }
            aliases.forEach { alias ->
                val partial = normalised.indexOfFirst { it.contains(alias) }
                if (partial >= 0) return partial
            }
            return -1
        }

        return PlaylistLayout(
            source = detectSource(header),
            titleColumn = find(titleAliases),
            artistColumn = find(artistAliases),
            albumColumn = find(albumAliases),
            videoIdColumn = find(videoIdAliases),
            isrcColumn = find(isrcAliases),
            durationColumn = find(durationAliases),
            urlColumn = find(urlAliases),
            hasHeader = true,
        )
    }

    /**
     * Strip a header down to letters and digits so `"Artist Name(s)"`, `"artist_name"` and
     * `"ArtistName"` all become `artistname`.
     */
    internal fun normalise(header: String): String =
        header.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Pull a YouTube video id out of a URL, when there is one.
     *
     * Handles the three shapes that appear in real exports:
     * `youtube.com/watch?v=ID`, `youtu.be/ID`, and `music.youtube.com/watch?v=ID`.
     * Returns null for Spotify/Apple links, which need a search instead.
     */
    fun extractYouTubeId(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        // A bare 11-character id is what Meld itself exports.
        if (trimmed.length == 11 && trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return trimmed
        }
        val looksYouTube =
            trimmed.contains("youtube.com/", ignoreCase = true) ||
                trimmed.contains("youtu.be/", ignoreCase = true)
        if (!looksYouTube) return null

        return when {
            trimmed.contains("youtu.be/", ignoreCase = true) ->
                trimmed.substringAfter("youtu.be/").substringBefore("?").substringBefore("&")
                    .substringBefore("/").takeIf { it.isNotBlank() }
            else ->
                trimmed.substringAfter("v=", "")
                    .substringBefore("&").takeIf { it.isNotBlank() }
        }?.takeIf { it.length == 11 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
    }

    /**
     * Parse a duration cell into seconds.
     *
     * Exports use three shapes: milliseconds (`271000`), `m:ss` (`4:31`), and `h:mm:ss`.
     * Returns null when the cell is empty or unparseable, so the caller can skip the check
     * rather than reject a track on bad metadata.
     */
    fun parseDurationSeconds(value: String): Int? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null

        // m:ss or h:mm:ss
        if (trimmed.contains(":")) {
            val parts = trimmed.split(":")
            val numbers = parts.map { it.trim().toIntOrNull() ?: return null }
            return when (numbers.size) {
                2 -> numbers[0] * 60 + numbers[1]
                3 -> numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
                else -> null
            }
        }

        val plain = trimmed.toLongOrNull() ?: return null
        // Anything this large is milliseconds (5 minutes = 300000); a 100000-second track
        // does not exist, so the threshold is safe.
        return if (plain > 100_000) (plain / 1000).toInt() else plain.toInt()
    }

    /**
     * Turn a parsed row into a track, given the detected layout.
     *
     * Returns null when the row has no usable title — a blank line, a separator, or a row
     * that only carries an index number.
     */
    fun toTrack(
        row: List<String>,
        layout: PlaylistLayout,
    ): ImportedTrack? {
        fun cell(index: Int): String? =
            if (index >= 0 && index < row.size) row[index].trim().takeIf { it.isNotEmpty() } else null

        val title = cell(layout.titleColumn) ?: return null

        // Prefer an explicit video id column, then a URL that happens to be a YouTube link.
        val videoId =
            cell(layout.videoIdColumn)?.let { PlaylistImportDetector.extractYouTubeId(it) }
                ?: cell(layout.urlColumn)?.let { PlaylistImportDetector.extractYouTubeId(it) }

        val artistCell = cell(layout.artistColumn)
        val artists =
            artistCell
                ?.split(';', ',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                .orEmpty()

        return ImportedTrack(
            videoId = videoId,
            isrc = cell(layout.isrcColumn),
            title = title,
            artists = artists,
            album = cell(layout.albumColumn),
            durationSec = cell(layout.durationColumn)?.let { PlaylistImportDetector.parseDurationSeconds(it) },
        )
    }
}
