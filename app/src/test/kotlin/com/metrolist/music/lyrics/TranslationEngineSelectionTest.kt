package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The "Automatic" engine must never silently override a provider the user configured, and
 * must not require an API key when the device can translate on its own.
 *
 * The resolution rule is duplicated here in its simplest form because the real one lives
 * inside [LyricsTranslationHelper.translateLyrics], which needs an Android Context. Keeping
 * the truth table pinned in a JVM test makes accidental behaviour changes obvious.
 */
class TranslationEngineSelectionTest {
    /**
     * Mirrors the branch in `LyricsTranslationHelper.translateLyrics`.
     */
    private fun resolve(
        preference: String,
        cloudKeyConfigured: Boolean,
        onDeviceAvailable: Boolean,
    ): String =
        when (TranslationEngine.fromPreference(preference)) {
            TranslationEngine.ON_DEVICE -> TranslationEngine.ON_DEVICE
            TranslationEngine.CLOUD -> TranslationEngine.CLOUD
            else -> if (cloudKeyConfigured || !onDeviceAvailable) TranslationEngine.CLOUD else TranslationEngine.ON_DEVICE
        }

    @Test
    fun `automatic prefers the cloud when a key is configured`() {
        assertEquals(
            TranslationEngine.CLOUD,
            resolve(TranslationEngine.AUTOMATIC, cloudKeyConfigured = true, onDeviceAvailable = true),
        )
    }

    @Test
    fun `automatic falls back to on-device without a key`() {
        assertEquals(
            TranslationEngine.ON_DEVICE,
            resolve(TranslationEngine.AUTOMATIC, cloudKeyConfigured = false, onDeviceAvailable = true),
        )
    }

    @Test
    fun `automatic stays on the cloud when neither is available`() {
        // Resolving to CLOUD means the user gets the actionable "API key required" error
        // rather than a dead on-device option.
        assertEquals(
            TranslationEngine.CLOUD,
            resolve(TranslationEngine.AUTOMATIC, cloudKeyConfigured = false, onDeviceAvailable = false),
        )
    }

    @Test
    fun `an explicit on-device choice is not overridden by a configured key`() {
        assertEquals(
            TranslationEngine.ON_DEVICE,
            resolve(TranslationEngine.ON_DEVICE, cloudKeyConfigured = true, onDeviceAvailable = true),
        )
    }

    @Test
    fun `an explicit cloud choice is respected even without a key`() {
        // The caller turns this into "API key required"; it must not silently go on-device.
        assertEquals(
            TranslationEngine.CLOUD,
            resolve(TranslationEngine.CLOUD, cloudKeyConfigured = false, onDeviceAvailable = true),
        )
    }

    @Test
    fun `unknown or legacy preferences fall back to automatic`() {
        assertEquals(TranslationEngine.AUTOMATIC, TranslationEngine.fromPreference(null))
        assertEquals(TranslationEngine.AUTOMATIC, TranslationEngine.fromPreference(""))
        assertEquals(TranslationEngine.AUTOMATIC, TranslationEngine.fromPreference("OpenRouter"))
    }
}
