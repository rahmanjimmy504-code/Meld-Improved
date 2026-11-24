/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for recognising third-party playlist exports.
 *
 * The layouts below are the real headers each service ships, including the punctuation and
 * capitalisation quirks — the whole point is that column order and naming differ, so a test
 * that used tidy invented headers would prove nothing.
 */
class PlaylistImportDetectorTest {
    // --- Source detection -------------------------------------------------------------

    private val spotifyHeader =
        listOf(
            "Track URI", "Track Name", "Artist URI(s)", "Artist Name(s)", "Album URI",
            "Album Name", "Album Artist Name(s)", "Album Release Date", "Disc Number",
            "Track Number", "Track Duration (ms)", "Popularity", "Explicit", "Added At", "Added By",
        )

    private val appleHeader =
        listOf(
            "Track ID", "Title", "Artist", "Album", "Genre", "Disc Number", "Track Number",
            "Duration", "ISRC",
        )

    private val youtubeTakeoutHeader =
        listOf("Song title", "Artist name(s)", "Album name", "Video ID", "Song duration (seconds)")

    private val meldHeader = listOf("Title", "Artist", "Album", "YouTube Video ID")

    @Test
    fun `recognises Spotify`() {
        assertEquals(PlaylistSource.SPOTIFY, PlaylistImportDetector.detectSource(spotifyHeader))
    }

    @Test
    fun `recognises Apple Music`() {
        assertEquals(PlaylistSource.APPLE_MUSIC, PlaylistImportDetector.detectSource(appleHeader))
    }

    @Test
    fun `recognises YouTube Music takeout`() {
        assertEquals(
            PlaylistSource.YOUTUBE_MUSIC,
            PlaylistImportDetector.detectSource(youtubeTakeoutHeader),
        )
    }

    @Test
    fun `recognises Meld's own export`() {
        assertEquals(PlaylistSource.MELD, PlaylistImportDetector.detectSource(meldHeader))
    }

    @Test
    fun `falls back to generic for a bare CSV`() {
        assertEquals(
            PlaylistSource.GENERIC,
            PlaylistImportDetector.detectSource(listOf("Title", "Artist")),
        )
    }

    // --- Column detection -------------------------------------------------------------

    @Test
    fun `finds Spotify's title and artist columns`() {
        val layout = PlaylistImportDetector.detectLayout(spotifyHeader)

        // "Track Name" is column 1, "Artist Name(s)" is column 3. The album/artist URI
        // columns sit in between and must not be mistaken for the real fields.
        assertEquals(1, layout.titleColumn)
        assertEquals(3, layout.artistColumn)
        assertEquals(5, layout.albumColumn)
    }

    @Test
    fun `finds Apple's title and artist columns where artist comes first`() {
        val layout = PlaylistImportDetector.detectLayout(appleHeader)

        // Apple puts the artist before the title — the inverse of Spotify.
        assertEquals(1, layout.titleColumn)
        assertEquals(2, layout.artistColumn)
        assertEquals(3, layout.albumColumn)
    }

    @Test
    fun `finds the YouTube video id column in a takeout export`() {
        val layout = PlaylistImportDetector.detectLayout(youtubeTakeoutHeader)

        assertTrue("takeout names exact video ids, so it must be treated as having them", layout.hasDirectIds)
        assertEquals(3, layout.videoIdColumn)
        assertEquals(4, layout.durationColumn)
    }

    @Test
    fun `prefers album name over album artist when both are present`() {
        val layout = PlaylistImportDetector.detectLayout(spotifyHeader)

        // Column 5 is "Album Name"; column 6 is "Album Artist Name(s)". Picking 6 would put
        // the performer in the album field.
        assertEquals(5, layout.albumColumn)
    }

    @Test
    fun `a layout without a title column is not usable`() {
        val layout = PlaylistImportDetector.detectLayout(listOf("Genre", "Year"))

        assertTrue(!layout.isUsable)
    }

    // --- Video id extraction ----------------------------------------------------------

    @Test
    fun `extracts the id from a watch url`() {
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistImportDetector.extractYouTubeId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `extracts the id from a music youtube url`() {
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistImportDetector.extractYouTubeId("https://music.youtube.com/watch?v=dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `extracts the id from a shortened url`() {
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistImportDetector.extractYouTubeId("https://youtu.be/dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `extracts the id when the url carries a playlist and timestamp`() {
        // The share format these exports actually contain — the extra parameters must not
        // end up glued onto the id.
        assertEquals(
            "dQw4w9WgXcQ",
            PlaylistImportDetector.extractYouTubeId(
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMabc&t=87",
            ),
        )
    }

    @Test
    fun `accepts a bare video id`() {
        assertEquals("dQw4w9WgXcQ", PlaylistImportDetector.extractYouTubeId("dQw4w9WgXcQ"))
    }

    @Test
    fun `returns null for a Spotify link, which needs a search`() {
        assertNull(
            PlaylistImportDetector.extractYouTubeId(
                "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT",
            ),
        )
    }

    @Test
    fun `returns null for junk`() {
        assertNull(PlaylistImportDetector.extractYouTubeId(""))
        assertNull(PlaylistImportDetector.extractYouTubeId("not a link"))
    }

    // --- Duration parsing -------------------------------------------------------------

    @Test
    fun `parses milliseconds`() {
        // Spotify's "Track Duration (ms)".
        assertEquals(271, PlaylistImportDetector.parseDurationSeconds("271000"))
    }

    @Test
    fun `parses m ss`() {
        assertEquals(271, PlaylistImportDetector.parseDurationSeconds("4:31"))
    }

    @Test
    fun `parses h mm ss`() {
        assertEquals(3661, PlaylistImportDetector.parseDurationSeconds("1:01:01"))
    }

    @Test
    fun `parses plain seconds`() {
        assertEquals(271, PlaylistImportDetector.parseDurationSeconds("271"))
    }

    @Test
    fun `returns null for an empty or unparseable duration`() {
        assertNull(PlaylistImportDetector.parseDurationSeconds(""))
        assertNull(PlaylistImportDetector.parseDurationSeconds("abc"))
    }

    // --- Row mapping ------------------------------------------------------------------

    @Test
    fun `maps a Spotify row`() {
        val layout = PlaylistImportDetector.detectLayout(spotifyHeader)
        val row =
            listOf(
                "spotify:track:4cOdK2wGLETKBW3PvgPWqT", "Never Gonna Give You Up", "",
                "Rick Astley", "spotify:album:6XhjNHCyCDyyGJRM5mg40G", "Whenever You Need Somebody",
                "Rick Astley", "1987-11-12", "1", "1", "213000", "80", "0", "2020-01-01", "someone",
            )

        val track = PlaylistImportDetector.toTrack(row, layout)!!

        assertEquals("Never Gonna Give You Up", track.title)
        assertEquals(listOf("Rick Astley"), track.artists)
        assertEquals("Whenever You Need Somebody", track.album)
        assertEquals(213, track.durationSec)
        // A Spotify export has no YouTube id, so this must stay null and fall back to search.
        assertNull(track.videoId)
    }

    @Test
    fun `maps a takeout row with a direct video id`() {
        val layout = PlaylistImportDetector.detectLayout(youtubeTakeoutHeader)
        val row = listOf("Never Gonna Give You Up", "Rick Astley", "Whenever You Need Somebody", "dQw4w9WgXcQ", "213")

        val track = PlaylistImportDetector.toTrack(row, layout)!!

        // This is the whole point: the id is used directly, no search.
        assertEquals("dQw4w9WgXcQ", track.videoId)
        assertEquals(213, track.durationSec)
    }

    @Test
    fun `splits multiple artists`() {
        val layout = PlaylistImportDetector.detectLayout(listOf("Title", "Artist"))
        val track = PlaylistImportDetector.toTrack(listOf("Song", "Artist One; Artist Two"), layout)!!

        assertEquals(listOf("Artist One", "Artist Two"), track.artists)
    }

    @Test
    fun `does not duplicate an artist listed twice`() {
        val layout = PlaylistImportDetector.detectLayout(listOf("Title", "Artist"))
        val track = PlaylistImportDetector.toTrack(listOf("Song", "Rick Astley; Rick Astley"), layout)!!

        assertEquals(listOf("Rick Astley"), track.artists)
    }

    @Test
    fun `returns null for a row with no title`() {
        val layout = PlaylistImportDetector.detectLayout(listOf("Title", "Artist"))

        assertNull(PlaylistImportDetector.toTrack(listOf("", "Rick Astley"), layout))
    }

    @Test
    fun `tolerates a short row`() {
        val layout = PlaylistImportDetector.detectLayout(listOf("Title", "Artist"))
        val track = PlaylistImportDetector.toTrack(listOf("Only A Title"), layout)!!

        assertEquals("Only A Title", track.title)
        assertTrue(track.artists.isEmpty())
    }

    // --- Header normalisation ---------------------------------------------------------

    @Test
    fun `normalises header punctuation and case`() {
        assertEquals("artistnames", PlaylistImportDetector.normalise("Artist Name(s)"))
        assertEquals("trackdurationms", PlaylistImportDetector.normalise("Track Duration (ms)"))
        assertEquals("songtitle", PlaylistImportDetector.normalise("Song title"))
    }
}
