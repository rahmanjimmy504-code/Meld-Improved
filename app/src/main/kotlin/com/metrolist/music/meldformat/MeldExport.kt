/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.metrolist.music.BuildConfig
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSong
import com.metrolist.music.utils.saveToPublicDocuments

/**
 * Entry points for the three `.meld` actions, kept out of the menu composables so the
 * playlist menu and the album menu share one implementation.
 */
object MeldExport {
    /** Assemble the document for a playlist's current contents. */
    suspend fun buildFor(
        context: Context,
        database: MusicDatabase,
        playlist: PlaylistEntity,
        songs: List<PlaylistSong>,
    ): MeldPlaylist =
        MeldPlaylistExporter.build(
            context = context,
            database = database,
            title = playlist.name,
            // PlaylistEntity has no description column; the field stays in the format so a
            // file exported by a future version can carry one.
            description = null,
            coverArtUrl = playlist.thumbnailUrl,
            songs = songs,
        )

    /** Build, write to the cache and hand off to the share sheet. */
    suspend fun share(
        context: Context,
        database: MusicDatabase,
        playlist: PlaylistEntity,
        songs: List<PlaylistSong>,
        chooserTitle: String,
    ) {
        val document = buildFor(context, database, playlist, songs)
        MeldPlaylistIO
            .writeToCache(context, document)
            .onSuccess { file ->
                val intent = MeldPlaylistIO.shareIntent(context, file, chooserTitle)
                if (intent != null) {
                    context.startActivity(intent)
                } else {
                    Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
            }
    }

    /** Build and copy into Documents/MetrolistExports. */
    suspend fun save(
        context: Context,
        database: MusicDatabase,
        playlist: PlaylistEntity,
        songs: List<PlaylistSong>,
    ) {
        val document = buildFor(context, database, playlist, songs)
        MeldPlaylistIO
            .writeToCache(context, document)
            .onSuccess { file ->
                saveToPublicDocuments(context, file, "application/json")
                    .onSuccess { Toast.makeText(context, R.string.export_success, Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show() }
            }.onFailure {
                Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
            }
    }

    /**
     * Build the deeplink and copy it.
     *
     * Returns the encoded result so the caller can show the "ready" dialog with the real
     * length, and so a too-long playlist can offer the file instead of copying a URL that
     * would be truncated by the receiving app.
     */
    suspend fun copyLink(
        context: Context,
        database: MusicDatabase,
        playlist: PlaylistEntity,
        songs: List<PlaylistSong>,
    ): MeldDeeplink.EncodeResult {
        val document = buildFor(context, database, playlist, songs)
        // Falls back to meld:// when no worker host is configured, so this keeps working
        // before the landing page exists.
        val result = MeldDeeplink.encodeShareable(document, BuildConfig.MELD_LINK_HOST)
        if (result is MeldDeeplink.EncodeResult.Success) {
            copyToClipboard(context, result.url)
        }
        return result
    }

    fun copyToClipboard(
        context: Context,
        text: String,
    ) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Meld playlist", text))
    }
}

/** Convenience for the menus: the clipboard confirmation. */
@Composable
fun rememberMeldCopiedToast(): () -> Unit {
    val context = LocalContext.current
    val text = stringResource(R.string.meld_link_copied)
    return { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
}
