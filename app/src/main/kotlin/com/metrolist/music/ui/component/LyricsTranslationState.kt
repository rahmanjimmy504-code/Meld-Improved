/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalDatabase
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.constants.AiProviderKey
import com.metrolist.music.constants.AiSystemPromptKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DeeplFormalityKey
import com.metrolist.music.constants.DefaultTranslateLanguage
import com.metrolist.music.constants.LyricsDetectedSourceLanguageKey
import com.metrolist.music.constants.LyricsOfflineModelConsentKey
import com.metrolist.music.constants.LyricsShowTranslationsKey
import com.metrolist.music.constants.LYRICS_ENGINE_AUTOMATIC
import com.metrolist.music.constants.LyricsTranslationEngineKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.OpenRouterBaseUrlKey
import com.metrolist.music.constants.OpenRouterDefaultBaseUrl
import com.metrolist.music.constants.OpenRouterDefaultModel
import com.metrolist.music.constants.OpenRouterModelKey
import com.metrolist.music.constants.TranslateLanguageKey
import com.metrolist.music.constants.TranslateModeKey
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LanguageTags
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.LyricsTranslationHelper
import com.metrolist.music.lyrics.MlKitOnDeviceTranslator
import com.metrolist.music.lyrics.TranslationEngine
import com.metrolist.music.lyrics.TranslationAlignment
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.launch

/**
 * Everything the lyrics views need to render and drive translation.
 *
 * Both [ExperimentalLyrics] and [OriginalLyrics] render the same data differently; sharing
 * this keeps the two in step. It also fixes three issues the duplicated code had:
 *
 *  * translations were drawn whenever they existed, with no way to hide them;
 *  * `hasActiveTranslations` leaked across tracks;
 *  * the `isCompositionActive` flag was a single boolean shared by every surface.
 */
class LyricsTranslationUiState(
    /** Whether translated lines should be drawn. Toggled from the lyrics view or settings. */
    val showTranslations: MutableState<Boolean>,
    val engine: String,
    val targetLanguage: String,
    val mode: String,
    val hasTranslations: Boolean,
    val onDeviceAvailable: Boolean,
    /** Asks the helper for translations; respects the selected engine. */
    val translate: () -> Unit,
    /**
     * Set when the user asked for on-device translation but has not yet agreed to the
     * Wi-Fi-only model download. The caller shows a dialog and then calls [acceptConsent].
     */
    val pendingConsent: () -> Boolean,
    val acceptConsent: () -> Unit,
    val dismissConsent: () -> Unit,
    /** Deletes the cached translation for the current track. */
    val clearStoredTranslation: () -> Unit,
)

/**
 * Wires lyrics translation into a lyrics view.
 *
 * @param lines the parsed lyric entries currently on screen.
 * @param lyricsEntity the row backing them, used as the per-track cache.
 * @param showLyrics whether the lyrics pane is actually visible. Translation is not
 *   requested while it is hidden.
 */
@Composable
fun rememberLyricsTranslationUiState(
    lines: List<LyricsEntry>,
    lyricsEntity: LyricsEntity?,
    showLyrics: Boolean,
): LyricsTranslationUiState {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val playerConnection = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()

    val showTranslations = rememberPreference(LyricsShowTranslationsKey, false)
    val engine = rememberPreference(LyricsTranslationEngineKey, LYRICS_ENGINE_AUTOMATIC).value
    val targetLanguage = rememberPreference(TranslateLanguageKey, DefaultTranslateLanguage).value
    val mode = rememberPreference(TranslateModeKey, "Literal").value

    val openRouterApiKey = rememberPreference(OpenRouterApiKey, "").value
    val openRouterBaseUrl = rememberPreference(OpenRouterBaseUrlKey, OpenRouterDefaultBaseUrl).value
    val openRouterModel = rememberPreference(OpenRouterModelKey, OpenRouterDefaultModel).value
    val deeplApiKey = rememberPreference(DeeplApiKey, "").value
    val deeplFormality = rememberPreference(DeeplFormalityKey, "default").value
    val aiProvider = rememberPreference(AiProviderKey, "OpenRouter").value
    val aiSystemPrompt = rememberPreference(AiSystemPromptKey, "").value

    val offlineModelConsent = rememberPreference(LyricsOfflineModelConsentKey, false)
    val detectedSourceLanguageState = rememberPreference(LyricsDetectedSourceLanguageKey, "")
    val detectedSourceLanguage = detectedSourceLanguageState.value

    // One translator instance per composition; it holds no state between calls.
    val onDeviceTranslator = remember { MlKitOnDeviceTranslator(context.applicationContext) }

    val currentSongId = playerConnection?.currentSong?.collectAsStateWithLifecycle(initialValue = null)?.value?.id

    val hasTranslations by LyricsTranslationHelper.hasActiveTranslations.collectAsStateWithLifecycle()

    // Count this surface as a live composition so results are applied while it is on
    // screen, and stop the job when it goes away (track change or pane dismissed).
    DisposableEffect(Unit) {
        LyricsTranslationHelper.setCompositionActive(true)
        onDispose {
            LyricsTranslationHelper.setCompositionActive(false)
            LyricsTranslationHelper.cancelTranslation()
        }
    }

    // A new track must not inherit the previous one's "translations available" state.
    LaunchedEffect(currentSongId) {
        LyricsTranslationHelper.onTrackChanged(currentSongId)
    }

    // Restore whatever is already cached for this track/language/mode.
    LaunchedEffect(lines, lyricsEntity, targetLanguage, mode, currentSongId) {
        if (lines.isNotEmpty() && lyricsEntity != null) {
            LyricsTranslationHelper.loadTranslationsFromDatabase(
                lyrics = lines,
                lyricsEntity = lyricsEntity,
                targetLanguage = targetLanguage,
                mode = mode,
            )
        }
    }

    // True while the consent dialog is up. Hoisted out of `translate` so the caller can
    // render the dialog from the returned state.
    val consentRequested = remember { mutableStateOf(false) }

    /**
     * Starts a translation. [sourceLanguage] is the language ML Kit has already been told
     * about; null lets the helper use whatever it can.
     */
    fun startTranslation(sourceLanguage: String?) {
        LyricsTranslationHelper.translateLyrics(
            lyrics = lines,
            targetLanguage = targetLanguage,
            apiKey = openRouterApiKey,
            baseUrl = openRouterBaseUrl,
            model = openRouterModel,
            mode = mode,
            scope = scope,
            context = context,
            provider = aiProvider,
            deeplApiKey = deeplApiKey,
            deeplFormality = deeplFormality,
            useStreaming = true,
            songId = currentSongId.orEmpty(),
            database = database,
            systemPrompt = aiSystemPrompt,
            engine = engine,
            onDeviceTranslator = onDeviceTranslator,
            detectedSourceLanguage = sourceLanguage,
        )
    }

    val translate: () -> Unit = {
        val translatable = TranslationAlignment.translatableIndices(lines)
        val cloudKey = if (aiProvider == "DeepL") deeplApiKey else openRouterApiKey
        val onDeviceUsable = onDeviceTranslator.isSupported
        val wantsOnDevice =
            TranslationEngine.fromPreference(engine) == TranslationEngine.ON_DEVICE ||
                (TranslationEngine.fromPreference(engine) == TranslationEngine.AUTOMATIC &&
                    cloudKey.isBlank() &&
                    onDeviceUsable)

        when {
            lines.isEmpty() || translatable.isEmpty() -> Unit

            // Nothing can translate: say so once rather than failing silently.
            cloudKey.isBlank() && !onDeviceUsable -> {
                Toast.makeText(context, R.string.lyrics_translation_need_key, Toast.LENGTH_SHORT).show()
            }

            // A ~30 MB model download is not something to start silently on first use.
            wantsOnDevice && !offlineModelConsent.value -> {
                consentRequested.value = true
            }

            else -> {
                val remembered = detectedSourceLanguage.takeIf { it.isNotBlank() }
                if (wantsOnDevice && remembered == null) {
                    // ML Kit cannot auto-detect, so identify the language once and remember
                    // it. This costs a few milliseconds and no model download.
                    val sample = translatable.take(8).joinToString(" ") { lines[it].text }
                    scope.launch {
                        val detected = onDeviceTranslator.detectLanguage(sample)
                        if (!detected.isNullOrBlank()) {
                            detectedSourceLanguageState.value = detected
                        }
                        startTranslation(detected)
                    }
                } else {
                    startTranslation(remembered)
                }
            }
        }
    }

    val clearStoredTranslation: () -> Unit = {
        val entity = lyricsEntity
        if (entity != null) {
            val cleared = LyricsTranslationHelper.clearTranslations(entity)
            scope.launch {
                database.query { upsert(cleared) }
                LyricsTranslationHelper.triggerClearTranslations()
            }
        } else {
            LyricsTranslationHelper.triggerClearTranslations()
        }
    }

    // The collector below lives longer than a single recomposition, so it must see the
    // latest lambda rather than the one captured when it was first launched.
    val currentTranslate by rememberUpdatedState(translate)

    // Manual trigger from the lyrics-view toggle or the 3-dot menu.
    LaunchedEffect(showLyrics) {
        LyricsTranslationHelper.manualTrigger.collect {
            if (showLyrics) currentTranslate()
        }
    }

    // "Clear translations" from the menu or settings. Keyed on `lines` so the effect
    // restarts with the list it clears.
    LaunchedEffect(lines) {
        LyricsTranslationHelper.clearTranslationsTrigger.collect {
            lines.forEach { it.translatedTextFlow.value = null }
        }
    }

    return LyricsTranslationUiState(
        showTranslations = showTranslations,
        engine = engine,
        targetLanguage = targetLanguage,
        mode = mode,
        hasTranslations = hasTranslations,
        onDeviceAvailable = onDeviceTranslator.isSupported,
        translate = translate,
        pendingConsent = { consentRequested.value },
        acceptConsent = {
            consentRequested.value = false
            offlineModelConsent.value = true
            val translatable = TranslationAlignment.translatableIndices(lines)
            val sample =
                if (translatable.isEmpty()) {
                    null
                } else {
                    translatable.take(8).joinToString(" ") { lines[it].text }
                }
            if (sample.isNullOrBlank()) {
                startTranslation(null)
            } else {
                scope.launch {
                    val detected = onDeviceTranslator.detectLanguage(sample)
                    if (!detected.isNullOrBlank()) {
                        detectedSourceLanguageState.value = detected
                    }
                    startTranslation(detected)
                }
            }
        },
        dismissConsent = { consentRequested.value = false },
        clearStoredTranslation = clearStoredTranslation,
    )
}

/** True when a stored translation would be reused rather than re-run. */
fun LyricsEntity?.hasStoredTranslationFor(
    targetLanguage: String,
    mode: String,
): Boolean = LyricsTranslationHelper.hasStoredTranslation(this, targetLanguage, mode)

/** Convenience for showing the language name in menus. */
fun languageDisplayName(tag: String): String = LyricsTranslationHelper.displayNameFor(tag)

/** True when [first] and [second] are the same language, so translating is pointless. */
fun sameLanguage(
    first: String,
    second: String,
): Boolean = LanguageTags.isSameLanguage(first, second)

/**
 * First-use consent for the on-device language model.
 *
 * Shown before the ~30 MB model is downloaded, because the download is the one part of
 * this feature the user cannot undo cheaply on a metered connection. The download itself
 * is still restricted to Wi-Fi by [com.metrolist.music.lyrics.MlKitOnDeviceTranslator].
 */
@Composable
fun LyricsTranslationConsentDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
) {
    if (!visible) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lyrics_translation_consent_title)) },
        text = { Text(stringResource(R.string.lyrics_translation_consent_message)) },
        confirmButton = {
            TextButton(onClick = onAccept) {
                Text(stringResource(R.string.lyrics_translation_consent_accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
