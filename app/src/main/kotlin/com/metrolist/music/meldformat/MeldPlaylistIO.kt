/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.metrolist.music.utils.saveToPublicDocuments
import timber.log.Timber
import java.io.File

/**
 * File and intent plumbing for `.meld` playlists.
 *
 * Files go through the existing `FileProvider` (`${applicationId}.FileProvider`), whose
 * `provider_paths.xml` already exposes `cache-path`, so writing into `cacheDir` is
 * shareable without any manifest change.
 */
object MeldPlaylistIO {
    /** `application/json` first; the octet-stream type is what some file managers report. */
    val MIME_TYPES =
        arrayOf(
            "application/json",
            "application/octet-stream",
            "text/plain",
        )

    const val EXTENSION = "meld"

    /**
     * Serialise the playlist into `cacheDir` and return the file.
     *
     * `cacheDir` rather than external storage because the file is transient: the share sheet
     * grants the receiving app read access through the provider, and the cache can be
     * reclaimed afterwards.
     */
    fun writeToCache(
        context: Context,
        playlist: MeldPlaylist,
        fileName: String = MeldPlaylistExporter.fileName(playlist.metadata.title),
    ): Result<File> =
        runCatching {
            val dir = File(context.cacheDir, "meld").apply { mkdirs() }
            val file = File(dir, fileName)
            file.writeText(MeldPlaylistCodec.encode(playlist), Charsets.UTF_8)
            file
        }.onFailure { Timber.tag(TAG).e(it, "Could not write .meld export") }

    fun shareIntent(
        context: Context,
        file: File,
        chooserTitle: String?,
    ): Intent? {
        val uri =
            runCatching { FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", file) }
                .onFailure { Timber.tag(TAG).e(it, "FileProvider rejected the export path") }
                .getOrNull() ?: return null

        val send =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        return Intent.createChooser(send, chooserTitle)
    }

    /** Copy into public `Documents/MetrolistExports/`, reusing the existing MediaStore path. */
    fun saveToDocuments(
        context: Context,
        file: File,
    ): Result<Uri> = saveToPublicDocuments(context, file, "application/json")

    /**
     * Read a playlist from a `content://` or `file://` URI.
     *
     * Size-capped before parsing: a malformed share of a huge file should fail fast rather
     * than build a giant string on a phone with little memory.
     */
    fun read(
        context: Context,
        uri: Uri,
        maxBytes: Int = 8 * 1024 * 1024,
    ): Result<MeldPlaylist> =
        runCatching {
            val text =
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    // Bounded read: InputStream.readNBytes is API 33 and minSdk is 26, and a
                    // cap checked after reading everything would defeat its own purpose.
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val read = stream.read(chunk)
                        if (read <= 0) break
                        if (buffer.size() + read > maxBytes) {
                            throw MeldFormatException(
                                "That file is too large to be a playlist (over ${maxBytes / 1024 / 1024} MB).",
                            )
                        }
                        buffer.write(chunk, 0, read)
                    }
                    String(buffer.toByteArray(), Charsets.UTF_8)
                } ?: throw MeldFormatException("Could not open that file.")

            MeldPlaylistCodec.decode(text)
        }.onFailure { Timber.tag(TAG).w(it, "Failed to read .meld from $uri") }

    /**
     * True when a URI's display name or MIME type suggests a `.meld` file.
     *
     * Used by the intent handler, where the MIME type alone is unreliable — some providers
     * report generic `application/octet-stream` for `.meld`.
     */
    fun looksLikeMeldFile(
        context: Context,
        uri: Uri,
    ): Boolean {
        val name = runCatching { displayName(context, uri) }.getOrNull()
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return isMeldFileName(name) || (mime in MIME_TYPES && name != null && isMeldFileName(name))
    }

    /** `.meld` and `.meld.json` both count; the latter is what some mail clients append. */
    fun isMeldFileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase()
        return lower.endsWith(".$EXTENSION") || lower.endsWith(".$EXTENSION.json")
    }

    private fun displayName(
        context: Context,
        uri: Uri,
    ): String? =
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }

    private const val TAG = "MeldIO"
}
