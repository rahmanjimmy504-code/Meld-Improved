/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.meldformat

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import timber.log.Timber

/**
 * Per-track trim points (a live intro, an outro to skip), carried in from a `.meld` file.
 *
 * **Stored in the same DataStore as the Qobuz overrides rather than in Room.** A trim is a
 * playback preference attached to a track, which is exactly what `qobuzMatchOverrides`
 * already does — and the alternative is a new column plus a 41→42 migration, which is the
 * single most dangerous thing to ship while unable to compile locally. [encode] and [decode]
 * are pure functions over a map, so moving to a Room column later is mechanical.
 *
 * Shape: `{ "<mediaId>": { "start": 1200, "end": 90000 } }`, where `end` may be absent for
 * "trim the intro only".
 */
object MeldTrims {
    private val Key = stringPreferencesKey("meldTrims")
    private const val TAG = "MeldTrims"

    data class Trim(
        val startMs: Long,
        val endMs: Long?,
    )

    suspend fun load(context: Context): Map<String, Trim> =
        runCatching { decode(context.dataStore.data.first()[Key]) }
            .onFailure { Timber.tag(TAG).w(it, "Could not read trims") }
            .getOrDefault(emptyMap())

    suspend fun trimFor(
        context: Context,
        mediaId: String,
    ): Trim? = load(context)[mediaId]

    suspend fun put(
        context: Context,
        mediaId: String,
        trim: Trim,
    ) {
        context.dataStore.edit { prefs ->
            val current = decode(prefs[Key]).toMutableMap()
            current[mediaId] = trim
            prefs[Key] = encode(current)
        }
    }

    /** Write many trims in one transaction — an import can carry hundreds. */
    suspend fun putAll(
        context: Context,
        trims: Map<String, Trim>,
    ) {
        if (trims.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = decode(prefs[Key]).toMutableMap()
            current.putAll(trims)
            prefs[Key] = encode(current)
        }
    }

    suspend fun remove(
        context: Context,
        mediaId: String,
    ) {
        context.dataStore.edit { prefs ->
            val current = decode(prefs[Key]).toMutableMap()
            if (current.remove(mediaId) != null) {
                prefs[Key] = encode(current)
            }
        }
    }

    // --- Pure codec, kept separate so it is testable without Android ---------------

    fun decode(json: String?): Map<String, Trim> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(json)
            buildMap {
                root.keys().forEach { mediaId ->
                    val obj = root.optJSONObject(mediaId) ?: return@forEach
                    val start = obj.optLong("start", 0L)
                    val end = if (obj.has("end") && !obj.isNull("end")) obj.getLong("end") else null
                    // Re-validate on read: a corrupt entry must be skipped, not crash the
                    // player when it tries to seek.
                    if (start >= 0 && (end == null || end > start)) {
                        put(mediaId, Trim(start, end))
                    }
                }
            }
        }.getOrElse {
            Timber.tag(TAG).w(it, "Discarding unreadable trims")
            emptyMap()
        }
    }

    fun encode(trims: Map<String, Trim>): String {
        val root = JSONObject()
        trims.forEach { (mediaId, trim) ->
            root.put(
                mediaId,
                JSONObject().apply {
                    put("start", trim.startMs)
                    if (trim.endMs != null) put("end", trim.endMs)
                },
            )
        }
        return root.toString()
    }
}
