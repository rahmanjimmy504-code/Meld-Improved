/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.Context
import android.net.Uri
import com.metrolist.music.db.MusicDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * The single place an incoming `.meld` arrives from, whatever route it took:
 * a `content://` share, a `file://` path, or a `meld://import?data=` link.
 *
 * The Activity and the deeplink handler both call [submit]; the UI collects [state]. Buffering
 * in a StateFlow rather than passing an Intent extra means the Activity can be relaunched
 * (rotation, process death recovery) without losing the import, which an extra would.
 */
object MeldImportEntry {
    /** What the UI should show. */
    sealed interface State {
        data object Idle : State

        data class Loading(
            val source: String?,
        ) : State

        data class Ready(
            val prepared: MeldImportViewModel.Prepared,
            /** Existing playlists the file could be merged into, empty when there are none. */
            val mergeTargets: List<MergeTarget>,
        ) : State

        data class Failed(
            val message: String,
        ) : State

        data class Done(
            val imported: Int,
            val playlistId: String,
        ) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Accept a URI (file share) and begin reading it. */
    suspend fun submit(
        context: Context,
        viewModel: MeldImportViewModel,
        uri: Uri,
    ) {
        _state.value = State.Loading(displayName(context, uri))
        runCatching {
            val playlist = MeldPlaylistIO.read(context, uri).getOrThrow()
            prepare(viewModel, playlist)
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Could not import $uri")
            _state.value = State.Failed(error.message ?: "Could not read that file")
        }
    }

    /** Accept a `meld://import?data=` link. */
    suspend fun submitLink(
        viewModel: MeldImportViewModel,
        uri: String,
    ) {
        _state.value = State.Loading(null)
        runCatching {
            val playlist = MeldDeeplink.decode(uri)
            prepare(viewModel, playlist)
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Could not import link")
            _state.value = State.Failed(error.message ?: "That link could not be read")
        }
    }

    /** True when [uri] is one this object can handle. */
    fun handles(context: Context, uri: Uri): Boolean =
        MeldDeeplink.isMeldLink(uri.toString()) || MeldPlaylistIO.looksLikeMeldFile(context, uri)

    suspend fun prepare(
        viewModel: MeldImportViewModel,
        playlist: MeldPlaylist,
        targetPlaylistId: String? = null,
    ) {
        runCatching {
            val targets = viewModel.mergeTargets().map { MergeTarget(it.id, it.name, it.songCount) }
            _state.value = State.Ready(viewModel.prepare(playlist, targetPlaylistId), targets)
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Could not plan import")
            _state.value = State.Failed(error.message ?: "Could not read that playlist")
        }
    }

    suspend fun apply(
        viewModel: MeldImportViewModel,
        mode: MeldImportViewModel.Mode,
        targetPlaylistId: String? = null,
    ) {
        val ready = _state.value as? State.Ready ?: return
        runCatching {
            val count = viewModel.performImport(ready.prepared, mode, targetPlaylistId)
            _state.value =
                State.Done(
                    imported = count,
                    playlistId = targetPlaylistId ?: viewModel.lastCreatedPlaylistId.orEmpty(),
                )
        }.onFailure { error ->
            Timber.tag(TAG).w(error, "Import failed")
            _state.value = State.Failed(error.message ?: "Import failed")
        }
    }

    /**
     * A playlist the import can be merged into.
     *
     * A plain pair rather than `PlaylistEntity` so this file stays free of Room types — the
     * UI only needs an id and a name.
     */
    data class MergeTarget(
        val id: String,
        val name: String,
        val songCount: Int,
    )

    fun reset() {
        _state.value = State.Idle
    }

    private fun displayName(
        context: Context,
        uri: Uri,
    ): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()

    private const val TAG = "MeldImportEntry"
}
