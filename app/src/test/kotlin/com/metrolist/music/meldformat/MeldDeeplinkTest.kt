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

    // --- https form ---------------------------------------------------------------

    @Test
    fun `the shareable link uses https when a host is configured`() {
        val encoded = MeldDeeplink.encodeShareable(playlist(5), "meld-links.example.workers.dev")

        val success = encoded as MeldDeeplink.EncodeResult.Success
        assertTrue(
            "expected an https link, got ${success.url}",
            success.url.startsWith("https://meld-links.example.workers.dev/m?d="),
        )
    }

    @Test
    fun `the shareable link falls back to meld scheme without a host`() {
        // The feature has to keep working before the worker is deployed.
        for (host in listOf(null, "", "   ")) {
            val encoded = MeldDeeplink.encodeShareable(playlist(2), host)

            val success = encoded as MeldDeeplink.EncodeResult.Success
            assertTrue("host=$host gave ${success.url}", success.url.startsWith("meld://import?data="))
        }
    }

    @Test
    fun `an https link round-trips`() {
        val original = playlist(4)
        val link =
            (MeldDeeplink.encodeShareable(original, "meld.example.workers.dev")
                as MeldDeeplink.EncodeResult.Success).url

        assertEquals(original, MeldDeeplink.decode(link))
    }

    @Test
    fun `both query parameter spellings are accepted`() {
        // `d` on the web form, `data` on the scheme. A redirect or a chat app can rewrite the
        // scheme but not the parameter, so both are read in either shape.
        val payload =
            (MeldDeeplink.encode(playlist(3)) as MeldDeeplink.EncodeResult.Success)
                .url.substringAfter("data=")

        assertEquals(playlist(3), MeldDeeplink.decode("meld://import?data=$payload"))
        assertEquals(playlist(3), MeldDeeplink.decode("meld://import?d=$payload"))
        assertEquals(playlist(3), MeldDeeplink.decode("https://host.example/m?d=$payload"))
        assertEquals(playlist(3), MeldDeeplink.decode("https://host.example/m?data=$payload"))
    }

    @Test
    fun `an https link on the wrong path is rejected`() {
        val payload =
            (MeldDeeplink.encode(playlist(1)) as MeldDeeplink.EncodeResult.Success)
                .url.substringAfter("data=")

        // The landing page is the only place that carries a payload; /listen and paths like
        // it belong to other features.
        assertFalse(MeldDeeplink.isMeldLink("https://host.example/listen?d=$payload"))
    }

    @Test
    fun `an https link to the right path without a payload is not a playlist link`() {
        assertFalse(MeldDeeplink.isMeldLink("https://host.example/m"))
    }

    @Test
    fun `a trailing slash on the https path still works`() {
        val payload =
            (MeldDeeplink.encode(playlist(1)) as MeldDeeplink.EncodeResult.Success)
                .url.substringAfter("data=")

        assertTrue(MeldDeeplink.isMeldLink("https://host.example/m/?d=$payload"))
    }

    @Test
    fun `a too-long playlist stays too long in the https form`() {
        // Rewrap should not quietly turn a failure into a success — the host adds characters.
        val result = MeldDeeplink.encodeShareable(playlist(1200), "meld.example.workers.dev")

        assertTrue("expected TooLong, got $result", result is MeldDeeplink.EncodeResult.TooLong)
    }
}
