/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

/**
 * `izzy` (the only F-Droid-compliant build) must not depend on ML Kit or any other
 * proprietary Play Services library, so this flavour always reports the on-device engine
 * as unavailable. The cloud providers keep working exactly as before.
 *
 * The shared UI reads [OnDeviceTranslator.isSupported] and hides the on-device option
 * rather than offering something that cannot work.
 */
class MlKitOnDeviceTranslator(
    @Suppress("UNUSED_PARAMETER") context: android.content.Context,
) : OnDeviceTranslator {
    override val isSupported: Boolean = false

    override suspend fun translateLines(
        lines: List<String>,
        targetLanguage: String,
        sourceLanguage: String,
    ): OnDeviceTranslationResult = OnDeviceTranslationResult.Error(OnDeviceFailure.UNAVAILABLE)

    override suspend fun detectLanguage(text: String): String? = null
}
