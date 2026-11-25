/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.ui.component.DefaultDialog

/**
 * Import confirmation for a `.meld` playlist.
 *
 * Shows where each track will come from *before* anything is written, because the
 * consequence of a wrong choice (merge vs. new) is not undoable. The per-strategy counts are
 * the honest summary: they say how many tracks will bind to an exact id, how many need a
 * search, and — importantly — how many could not be resolved and will therefore be absent.
 */
data class MeldImportSummary(
    val title: String,
    val description: String?,
    val trackCount: Int,
    val manualOverrides: Int,
    val exactIds: Int,
    val qobuz: Int,
    val isrc: Int,
    val fuzzy: Int,
    val unresolvable: Int,
    val alreadyInTarget: Int = 0,
)

/** Build the summary the dialog displays, from a plan. */
fun MeldPlaylist.summarise(
    plans: List<MeldResolutionPlanner.Plan>,
    alreadyInTarget: Int = 0,
): MeldImportSummary =
    MeldImportSummary(
        title = metadata.title,
        description = metadata.description,
        trackCount = tracks.size,
        manualOverrides = plans.count { it.strategy == MeldResolutionPlanner.Strategy.MANUAL_OVERRIDE },
        exactIds = plans.count { it.strategy == MeldResolutionPlanner.Strategy.YOUTUBE_ID },
        qobuz = plans.count { it.strategy == MeldResolutionPlanner.Strategy.QOBUZ },
        isrc = plans.count { it.strategy == MeldResolutionPlanner.Strategy.ISRC },
        fuzzy = plans.count { it.strategy == MeldResolutionPlanner.Strategy.FUZZY },
        unresolvable = plans.count { it.strategy == MeldResolutionPlanner.Strategy.UNRESOLVABLE },
        alreadyInTarget = alreadyInTarget,
    )

@Composable
fun MeldImportDialog(
    summary: MeldImportSummary,
    mergeTargets: List<MeldImportEntry.MergeTarget>,
    onDismiss: () -> Unit,
    onImportAsNew: () -> Unit,
    onMerge: (targetId: String) -> Unit,
) {
    // Merging needs a target that already exists; with an empty library there is nothing to
    // merge into, so the button is absent rather than disabled-and-mysterious.
    val canMerge = mergeTargets.isNotEmpty()
    var showTargetPicker by remember { mutableStateOf(false) }

    if (showTargetPicker) {
        MergeTargetPicker(
            targets = mergeTargets,
            onDismiss = { showTargetPicker = false },
            onPick = { targetId ->
                showTargetPicker = false
                onMerge(targetId)
            },
        )
        return
    }
    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(stringResource(R.string.meld_import_title)) },
        horizontalAlignment = Alignment.Start,
        buttons = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
            if (canMerge) {
                TextButton(onClick = { showTargetPicker = true }) {
                    Text(stringResource(R.string.meld_import_merge))
                }
            }
            TextButton(onClick = onImportAsNew) {
                Text(stringResource(R.string.meld_import_as_new))
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = summary.title,
                style = MaterialTheme.typography.titleMedium,
            )
            summary.description?.let { description ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.meld_import_track_count, summary.trackCount),
                style = MaterialTheme.typography.bodyMedium,
            )

            Spacer(Modifier.height(12.dp))
            // Only show a row when it has a count; an empty "0 manual overrides" line is
            // noise in a dialog people want to dismiss quickly.
            if (summary.manualOverrides > 0) {
                SummaryRow(R.string.meld_import_manual, summary.manualOverrides)
            }
            if (summary.exactIds > 0) {
                SummaryRow(R.string.meld_import_exact, summary.exactIds)
            }
            if (summary.qobuz > 0) {
                SummaryRow(R.string.meld_import_qobuz, summary.qobuz)
            }
            if (summary.isrc > 0) {
                SummaryRow(R.string.meld_import_isrc, summary.isrc)
            }
            if (summary.fuzzy > 0) {
                SummaryRow(R.string.meld_import_search, summary.fuzzy)
            }
            if (summary.alreadyInTarget > 0) {
                SummaryRow(R.string.meld_import_duplicates, summary.alreadyInTarget)
            }

            if (summary.unresolvable > 0) {
                Spacer(Modifier.height(12.dp))
                // Being explicit matters: these tracks will not appear, and the user should
                // know before importing rather than counting rows afterwards.
                Text(
                    text = stringResource(R.string.meld_import_unresolvable, summary.unresolvable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * Which playlist to merge into.
 *
 * Shown as its own dialog rather than a dropdown inside the summary: picking a destination is
 * a separate decision from confirming the import, and mixing the two makes an irreversible
 * action feel casual.
 */
@Composable
private fun MergeTargetPicker(
    targets: List<MeldImportEntry.MergeTarget>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(stringResource(R.string.meld_import_merge_into)) },
        horizontalAlignment = Alignment.Start,
        buttons = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            targets.forEach { target ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(target.id) }
                            .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = target.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = stringResource(R.string.meld_import_track_count, target.songCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryRow(
    labelRes: Int,
    count: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/** Small confirmation shown after a successful export, listing the payload size. */
@Composable
fun MeldDeeplinkReadyDialog(
    url: String,
    length: Int,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
) {
    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(stringResource(R.string.meld_link_ready)) },
        horizontalAlignment = Alignment.Start,
        buttons = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(android.R.string.cancel))
            }
            TextButton(onClick = onCopy) {
                Text(stringResource(R.string.meld_link_copy))
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.meld_link_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.meld_link_length, length),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
