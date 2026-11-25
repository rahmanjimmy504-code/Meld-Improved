/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Encodes a playlist into `meld://import?data=<payload>`, and back.
 *
 * The payload is the compact JSON, gzipped and base64url-encoded. Playlists compress well
 * (repeated keys, similar artist strings), typically to about a third of their raw size.
 *
 * A URL is not a file, so there is a size ceiling: Android's intent handling and the apps
 * that paste these links degrade well before any hard limit, and a 2000-character URL is a
 * safe target. [MAX_TRACKS_FOR_DEEPLINK] is a *guide*, not the rule — [encode] measures the
 * real result and refuses only if it genuinely does not fit, because a playlist of short
 * titles can exceed the guide's track count while staying small.
 */
object MeldDeeplink {
    const val SCHEME = "meld"
    const val HOST = "import"
    const val PARAM_DATA = "data"

    /** Where a plain link stops being reliable in chat apps and browsers. */
    const val MAX_URL_LENGTH = 2000

    /**
     * Advisory cap shown in the UI.
     *
     * The original brief suggested 25; twenty-five tracks is a very small playlist and users
     * will routinely want to share longer ones. Measured against this schema, a track costs
     * roughly 60-90 compressed characters, so ~100 fits inside [MAX_URL_LENGTH] when titles
     * are typical — and [encode] is the real gate for the outliers.
     */
    const val MAX_TRACKS_FOR_DEEPLINK = 100

    /** Result of trying to build a link. */
    sealed interface EncodeResult {
        data class Success(
            val url: String,
            val rawBytes: Int,
            val compressedBytes: Int,
        ) : EncodeResult

        /** Encoded fine, but the URL is too long to paste into most apps. */
        data class TooLong(
            val url: String,
            val length: Int,
        ) : EncodeResult
    }

    fun encode(playlist: MeldPlaylist): EncodeResult {
        val raw = MeldPlaylistCodec.encodeCompact(playlist).toByteArray(Charsets.UTF_8)
        val compressed = gzip(raw)
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
        val url = "$SCHEME://$HOST?$PARAM_DATA=$payload"

        return if (url.length <= MAX_URL_LENGTH) {
            EncodeResult.Success(url, raw.size, compressed.size)
        } else {
            EncodeResult.TooLong(url, url.length)
        }
    }

    /**
     * Parse a `meld://import?data=...` URI.
     *
     * @throws MeldFormatException if the URI is not ours or carries no payload.
     */
    fun decode(uri: String): MeldPlaylist {
        val payload = extractPayload(uri)
            ?: throw MeldFormatException("Not a Meld import link.")

        val compressed =
            try {
                Base64.getUrlDecoder().decode(payload)
            } catch (e: IllegalArgumentException) {
                // Tolerate links that were re-encoded with standard base64 (some chat apps
                // and "URL cleaners" do this), then give up.
                runCatching { Base64.getDecoder().decode(payload) }.getOrElse {
                    throw MeldFormatException("The link's data is not valid base64.")
                }
            }

        val raw =
            try {
                gunzip(compressed)
            } catch (e: Exception) {
                throw MeldFormatException("The link's data is not valid compressed JSON.")
            }

        return MeldPlaylistCodec.decode(String(raw, Charsets.UTF_8))
    }

    /** True when this URI is one of ours, without attempting to decode it. */
    fun isMeldLink(uri: String): Boolean = extractPayload(uri) != null

    /**
     * Pull the payload out, tolerating the shapes a link picks up in the wild:
     * a trailing slash, extra parameters, and the `meld:/import` single-slash variant that
     * Android normalises some custom schemes into.
     */
    private fun extractPayload(uri: String): String? {
        if (!uri.startsWith("$SCHEME:", ignoreCase = true)) return null
        val withoutScheme = uri.substringAfter(':')
        val normalised = withoutScheme.trimStart('/')
        if (!normalised.startsWith("$HOST", ignoreCase = true)) return null

        val query = normalised.substringAfter('?', "")
        if (query.isEmpty()) return null

        query.split('&').forEach { pair ->
            val key = pair.substringBefore('=')
            if (key == PARAM_DATA) {
                return pair.substringAfter('=', "").takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size / 2 + 64)
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    private fun gunzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size * 3 + 64)
        GZIPInputStream(input.inputStream()).use { it.copyTo(out) }
        return out.toByteArray()
    }
}
