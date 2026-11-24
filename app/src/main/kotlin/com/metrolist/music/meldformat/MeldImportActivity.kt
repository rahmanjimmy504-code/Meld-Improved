/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.metrolist.music.R
import com.metrolist.music.ui.theme.MetrolistTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The screen a `.meld` file or link opens into.
 *
 * A separate Activity rather than a route in the main nav graph because the intent arrives
 * cold, from a file manager, with the app never having been opened — the import must not
 * depend on the main screen having composed.
 */
@AndroidEntryPoint
class MeldImportActivity : ComponentActivity() {
    private val viewModel: MeldImportViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Only act on first creation: a configuration change re-delivers the same intent and
        // would discard an import the user is already looking at.
        if (savedInstanceState == null) {
            // consumeIntent touches the ContentResolver, so it must not run on the main thread.
            lifecycleScope.launch { consumeIntent() }
        }

        setContent {
            MetrolistTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    MeldImportScreen(viewModel = viewModel, onClose = { finish() })
                }
            }
        }
    }

    private suspend fun consumeIntent() {
        val uri = intent?.data
        if (uri == null) {
            Toast.makeText(this, R.string.meld_import_failed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val isLink = uri.scheme?.equals(MeldDeeplink.SCHEME, ignoreCase = true) == true
        when {
            isLink -> MeldImportEntry.submitLink(viewModel, uri.toString())

            MeldImportEntry.handles(this, uri) -> MeldImportEntry.submit(this, viewModel, uri)

            else -> {
                // The manifest filter is narrow, but a plain JSON file can still arrive via
                // "open with". Say so plainly rather than surfacing a parse error.
                Timber.tag(TAG).d("Rejected non-Meld URI $uri")
                Toast.makeText(this, R.string.meld_import_failed, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private companion object {
        const val TAG = "MeldImportActivity"
    }
}

/**
 * The import surface: a spinner, the confirmation, or the outcome — one at a time, because
 * this screen is reached from outside the app and there is nothing else to do here.
 */
@Composable
private fun MeldImportScreen(
    viewModel: MeldImportViewModel,
    onClose: () -> Unit,
) {
    val state by MeldImportEntry.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = state) {
            is MeldImportEntry.State.Loading ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Text(
                        text = current.source ?: stringResource(R.string.meld_import_title),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

            is MeldImportEntry.State.Ready ->
                MeldImportDialog(
                    summary = current.prepared.summary,
                    // Merge is offered whenever there is at least one playlist to merge into;
                    // the user picks which inside the dialog.
                    mergeTargets = current.mergeTargets,
                    onDismiss = {
                        MeldImportEntry.reset()
                        onClose()
                    },
                    onImportAsNew = {
                        scope.launch { MeldImportEntry.apply(viewModel, MeldImportViewModel.Mode.AS_NEW) }
                    },
                    onMerge = { targetId ->
                        scope.launch {
                            MeldImportEntry.apply(viewModel, MeldImportViewModel.Mode.MERGE, targetId)
                        }
                    },
                )

            is MeldImportEntry.State.Failed ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = current.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(
                        onClick = {
                            MeldImportEntry.reset()
                            onClose()
                        },
                    ) {
                        Text(stringResource(android.R.string.ok))
                    }
                }

            is MeldImportEntry.State.Done ->
                // The import is already written; close and let the library show it.
                LaunchedEffect(current) {
                    MeldImportEntry.reset()
                    onClose()
                }

            MeldImportEntry.State.Idle -> Unit
        }
    }
}
