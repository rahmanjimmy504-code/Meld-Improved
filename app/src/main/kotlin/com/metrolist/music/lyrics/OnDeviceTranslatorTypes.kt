/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

/**
 * Why an on-device translation could not be produced.
 *
 * The translation pipeline turns these into localized messages, so nothing in here is
 * user-facing text. Kept separate from the ML Kit implementation so that the `izzy`
 * flavour — which must not depend on ML Kit — can expose the same types and a stub.
 */
enum class OnDeviceFailure {
    /** This build has no on-device engine at all (the izzy/F-Droid flavour). */
    UNAVAILABLE,

    /** The engine is shipped but unusable right now, e.g. no Google Play Services. */
    NOT_READY,

    /** Either the source or the target language has no on-device model. */
    UNSUPPORTED_LANGUAGE,

    /** The ~30 MB per-language model could not be downloaded. */
    MODEL_DOWNLOAD,

    /** The model was present but translating the text failed. */
    TRANSLATION,
}

sealed interface OnDeviceTranslationResult {
    data class Success(val lines: List<String>) : OnDeviceTranslationResult

    data class Error(
        val failure: OnDeviceFailure,
        val detail: String? = null,
    ) : OnDeviceTranslationResult
}

/**
 * Contract implemented once per product flavour:
 *
 *  * `foss` / `gms` — a real ML Kit backed implementation.
 *  * `izzy` — a stub that always reports [OnDeviceFailure.UNAVAILABLE].
 *
 * ML Kit is referenced only from those flavour source sets, so the main source set stays
 * free of proprietary dependencies. This mirrors how [com.metrolist.music.playback.CastConnectionHandler]
 * is provided per flavour.
 */
interface OnDeviceTranslator {
    /** Whether this build ships an on-device engine at all. */
    val isSupported: Boolean

    /**
     * Translates one entry per input line, preserving order and count.
     *
     * Implementations must not drop or reorder lines: the caller maps them back onto
     * lyric entries by index, so an off-by-one shifts every subsequent line.
     */
    suspend fun translateLines(
        lines: List<String>,
        targetLanguage: String,
        sourceLanguage: String,
    ): OnDeviceTranslationResult

    /**
     * Best-effort language detection for [text], as a BCP-47 tag such as `es` or `ja`.
     * Returns `null` when the language cannot be determined.
     */
    suspend fun detectLanguage(text: String): String?
}
