/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows

class MeldDeeplinkTest {
    private fun track(
        position: Int,
        title: String = "Midnight City",
        youtubeId: String = "dX3k_QDnzHE",
    ) = MeldTrack(
        position = position,
        title = title,
        artist = "M83",
        album = "Hurry Up, We're Dreaming",
        durationMs = 243_960,
        identifiers =
            MeldIdentifiers(
                isrc = "FR9W11113142",
                spotifyUri = "spotify:track:1eyzqe2QqGZUmfcPZtrIyt",
                youtubeVideoId = youtubeId,
            ),
    )

    private fun playlist(count: Int): MeldPlaylist =
        MeldPlaylist(
            metadata = MeldMetadata(title = "Late Night Drive", trackCount = count),
            tracks = (1..count).map { track(it, "Track $it") },
        )

    @Test
    fun `round-trips a playlist through the link`() {
        val original = playlist(5)

        val encoded = MeldDeeplink.encode(original) as MeldDeeplink.EncodeResult.Success
        val decoded = MeldDeeplink.decode(encoded.url)

        assertEquals(original, decoded)
    }

    @Test
    fun `the url uses the documented scheme`() {
        val encoded = MeldDeeplink.encode(playlist(1)) as MeldDeeplink.EncodeResult.Success

        assertTrue(encoded.url.startsWith("meld://import?data="))
    }

    @Test
    fun `the payload is url-safe base64`() {
        val encoded = MeldDeeplink.encode(playlist(10)) as MeldDeeplink.EncodeResult.Success
        val payload = encoded.url.substringAfter("data=")

        // Standard base64 would produce + and /, which break inside a URL; unpadded
        // base64url uses - and _ and no '='.
        assertFalse("payload must not contain '+'", payload.contains('+'))
        assertFalse("payload must not contain '/'", payload.contains('/'))
        assertFalse("payload must not be padded", payload.contains('='))
    }

    @Test
    fun `compression actually shrinks the payload`() {
        val encoded = MeldDeeplink.encode(playlist(20)) as MeldDeeplink.EncodeResult.Success

        assertTrue(
            "compressed ${encoded.compressedBytes} should be well under raw ${encoded.rawBytes}",
            encoded.compressedBytes < encoded.rawBytes / 2,
        )
    }

    @Test
    fun `a hundred tracks still fits in a pasteable url`() {
        // The brief suggested a 25-track cap; that is far smaller than playlists people
        // actually share. The real gate is the encoded length, checked here.
        val result = MeldDeeplink.encode(playlist(MeldDeeplink.MAX_TRACKS_FOR_DEEPLINK))

        assertTrue("100 tracks should still encode, got $result", result is MeldDeeplink.EncodeResult.Success)
        assertTrue((result as MeldDeeplink.EncodeResult.Success).url.length <= MeldDeeplink.MAX_URL_LENGTH)
    }

    @Test
    fun `a very large playlist reports too long instead of silently truncating`() {
        val result = MeldDeeplink.encode(playlist(1200))

        assertTrue("expected TooLong, got $result", result is MeldDeeplink.EncodeResult.TooLong)
    }

    @Test
    fun `accepts a link that picked up a trailing slash and extra params`() {
        val encoded = MeldDeeplink.encode(playlist(2)) as MeldDeeplink.EncodeResult.Success
        val payload = encoded.url.substringAfter("data=")
        val mangled = "meld://import/?data=$payload&utm_source=chat"

        assertEquals(playlist(2).metadata.title, MeldDeeplink.decode(mangled).metadata.title)
    }

    @Test
    fun `rejects a link with no payload`() {
        assertThrows(MeldFormatException::class.java) { MeldDeeplink.decode("meld://import") }
    }

    @Test
    fun `rejects a link that is not ours`() {
        assertThrows(MeldFormatException::class.java) { MeldDeeplink.decode("https://example.com/?data=abc") }
    }

    @Test
    fun `rejects a payload that is not valid base64`() {
        assertThrows(MeldFormatException::class.java) { MeldDeeplink.decode("meld://import?data=!!!not-base64!!!") }
    }

    @Test
    fun `isMeldLink identifies our links without decoding them`() {
        val encoded = MeldDeeplink.encode(playlist(1)) as MeldDeeplink.EncodeResult.Success

        assertTrue(MeldDeeplink.isMeldLink(encoded.url))
        assertFalse(MeldDeeplink.isMeldLink("https://open.spotify.com/track/abc"))
        assertFalse(MeldDeeplink.isMeldLink("meld://import"))
    }
}
