/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows

/**
 * Tests for the `.meld` interchange format.
 *
 * The sample below is the exact document from the feature specification, so the field names
 * are pinned to what other implementations will read.
 */
class MeldPlaylistFormatTest {
    private val sampleJson =
        """
        {
          "format": "meld-playlist",
          "version": 1,
          "metadata": {
            "title": "Late Night Drive (Lossless + Edits)",
            "description": "Includes custom live intros and Qobuz Hi-Res mappings",
            "created_at": "2026-11-24T17:10:00Z",
            "cover_art_url": null,
            "track_count": 2
          },
          "tracks": [
            {
              "position": 1,
              "title": "Midnight City",
              "artist": "M83",
              "album": "Hurry Up, We're Dreaming",
              "duration_ms": 243960,
              "identifiers": {
                "isrc": "FR9W11113142",
                "spotify_uri": "spotify:track:1eyzqe2QqGZUmfcPZtrIyt",
                "qobuz_track_id": 14681932,
                "youtube_video_id": "dX3k_QDnzHE"
              },
              "resolution_hints": {
                "is_manual_override": false,
                "preferred_source": "qobuz",
                "start_offset_ms": 0,
                "end_offset_ms": null
              }
            }
          ]
        }
        """.trimIndent()

    @Test
    fun `parses the specification's example document`() {
        val playlist = MeldPlaylistCodec.decode(sampleJson)

        assertEquals("meld-playlist", playlist.format)
        assertEquals(1, playlist.version)
        assertEquals("Late Night Drive (Lossless + Edits)", playlist.metadata.title)
        assertEquals("Includes custom live intros and Qobuz Hi-Res mappings", playlist.metadata.description)
        assertEquals("2026-11-24T17:10:00Z", playlist.metadata.createdAt)
        assertNull(playlist.metadata.coverArtUrl)
        assertEquals(2, playlist.metadata.trackCount)

        assertEquals(1, playlist.tracks.size)
        val track = playlist.tracks.first()
        assertEquals(1, track.position)
        assertEquals("Midnight City", track.title)
        assertEquals("M83", track.artist)
        assertEquals("Hurry Up, We're Dreaming", track.album)
        assertEquals(243_960L, track.durationMs)

        assertEquals("FR9W11113142", track.identifiers.isrc)
        assertEquals("spotify:track:1eyzqe2QqGZUmfcPZtrIyt", track.identifiers.spotifyUri)
        assertEquals(14_681_932L, track.identifiers.qobuzTrackId)
        assertEquals("dX3k_QDnzHE", track.identifiers.youtubeVideoId)

        assertFalse(track.resolutionHints.isManualOverride)
        assertEquals("qobuz", track.resolutionHints.preferredSource)
        assertEquals(0L, track.resolutionHints.startOffsetMs)
        assertNull(track.resolutionHints.endOffsetMs)
    }

    @Test
    fun `snake_case field names are used on the wire`() {
        // Other implementations read these keys, so the exact spelling is part of the format.
        val encoded = MeldPlaylistCodec.encode(MeldPlaylistCodec.decode(sampleJson))

        assertTrue(encoded.contains("\"created_at\""))
        assertTrue(encoded.contains("\"track_count\""))
        assertTrue(encoded.contains("\"duration_ms\""))
        assertTrue(encoded.contains("\"youtube_video_id\""))
        assertTrue(encoded.contains("\"resolution_hints\""))
        assertTrue(encoded.contains("\"is_manual_override\""))
        assertTrue(encoded.contains("\"start_offset_ms\""))
        // And the Kotlin property names must not leak.
        assertFalse(encoded.contains("\"createdAt\""))
        assertFalse(encoded.contains("\"youtubeVideoId\""))
    }

    @Test
    fun `round-trips without loss`() {
        val original = MeldPlaylistCodec.decode(sampleJson)
        val again = MeldPlaylistCodec.decode(MeldPlaylistCodec.encode(original))

        assertEquals(original, again)
    }

    @Test
    fun `rejects a document that is not a Meld playlist`() {
        val json = """{"format":"something-else","version":1,"metadata":{"title":"x"}}"""

        val error = assertThrowsMeldFormat { MeldPlaylistCodec.decode(json) }
        assertTrue(error.message!!.contains("Not a Meld playlist"))
    }

    @Test
    fun `rejects a newer format version with an actionable message`() {
        val json = """{"format":"meld-playlist","version":99,"metadata":{"title":"x"}}"""

        val error = assertThrowsMeldFormat { MeldPlaylistCodec.decode(json) }
        assertTrue("the message must tell the user to update", error.message!!.contains("newer version"))
    }

    @Test
    fun `ignores fields it does not recognise`() {
        // Forward compatibility: a newer Meld adding keys must not break an older build.
        val json =
            """
            {
              "format": "meld-playlist",
              "version": 1,
              "metadata": { "title": "x", "mood": "nocturnal", "bpm": 118 },
              "tracks": [],
              "generated_by": "Meld 2.0"
            }
            """.trimIndent()

        val playlist = MeldPlaylistCodec.decode(json)

        assertEquals("x", playlist.metadata.title)
    }

    @Test
    fun `tolerates a track with no identifiers`() {
        val json =
            """
            {
              "format": "meld-playlist",
              "version": 1,
              "metadata": { "title": "x" },
              "tracks": [ { "position": 1, "title": "Untitled" } ]
            }
            """.trimIndent()

        val track = MeldPlaylistCodec.decode(json).tracks.single()

        assertNull(track.identifiers.youtubeVideoId)
        assertNull(track.identifiers.isrc)
        // Defaults, not nulls — the trim logic relies on these being present.
        assertEquals(0L, track.resolutionHints.startOffsetMs)
        assertNull(track.resolutionHints.endOffsetMs)
        assertFalse(track.resolutionHints.isManualOverride)
    }

    @Test
    fun `pre-check recognises a Meld document and rejects other JSON`() {
        assertTrue(MeldPlaylistCodec.looksLikeMeldPlaylist(sampleJson))
        assertFalse(MeldPlaylistCodec.looksLikeMeldPlaylist("""{"hello":"world"}"""))
        assertFalse(MeldPlaylistCodec.looksLikeMeldPlaylist("not json at all"))
    }

    /** JUnit 4 has no kotlin.test equivalent here, so unwrap the one exception type we throw. */
    private fun assertThrowsMeldFormat(block: () -> Unit): MeldFormatException =
        assertThrows(MeldFormatException::class.java) { block() }
}
