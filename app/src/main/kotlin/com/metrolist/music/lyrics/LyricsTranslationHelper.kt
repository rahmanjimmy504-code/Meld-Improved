/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import android.content.Context
import com.metrolist.music.R
import com.metrolist.music.api.DeepLService
import com.metrolist.music.api.OpenRouterService
import com.metrolist.music.api.OpenRouterStreamingService
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.LyricsEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Engines that can translate lyrics. Kept out of [com.metrolist.music.constants.PreferenceKeys]
 * so plain unit tests can reference them without an Android runtime; the persisted values
 * are the names of these constants.
 */
object TranslationEngine {
    /** Cloud provider with a configured key, otherwise the on-device engine. */
    const val AUTOMATIC = com.metrolist.music.constants.LYRICS_ENGINE_AUTOMATIC
    const val CLOUD = com.metrolist.music.constants.LYRICS_ENGINE_CLOUD
    const val ON_DEVICE = com.metrolist.music.constants.LYRICS_ENGINE_ON_DEVICE

    val values = listOf(AUTOMATIC, CLOUD, ON_DEVICE)

    fun fromPreference(raw: String?): String = raw?.takeIf { it in values } ?: AUTOMATIC
}

/**
 * Translates lyrics line-by-line and keeps the result in sync with the `lyrics` table.
 *
 * Design notes:
 *
 *  * **Persistence is already keyed by track.** [LyricsEntity] is keyed by the song id, so
 *    repeat plays read the cached translation instead of re-running an engine. No schema
 *    change was needed for this feature.
 *  * **Composition tracking is a counter, not a flag.** Two surfaces can show lyrics at
 *    once (the full player and the inline pane). With a boolean the first one to be
 *    disposed marked everything inactive and the surviving view silently dropped its
 *    result.
 *  * **Line mapping goes through [TranslationAlignment].** Every write path (streaming,
 *    final, cache, database reload) uses the same index mapping, so a translation cannot
 *    drift by one line.
 */
object LyricsTranslationHelper {
    private val _status = MutableStateFlow<TranslationStatus>(TranslationStatus.Idle)
    val status: StateFlow<TranslationStatus> = _status.asStateFlow()

    private val _hasActiveTranslations = MutableStateFlow(false)
    val hasActiveTranslations: StateFlow<Boolean> = _hasActiveTranslations.asStateFlow()

    /** Song id the current [status] belongs to, so consumers can ignore stale statuses. */
    private val _statusSongId = MutableStateFlow<String?>(null)
    val statusSongId: StateFlow<String?> = _statusSongId.asStateFlow()

    private val _manualTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val manualTrigger: SharedFlow<Unit> = _manualTrigger.asSharedFlow()

    private val _clearTranslationsTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val clearTranslationsTrigger: SharedFlow<Unit> = _clearTranslationsTrigger.asSharedFlow()

    private var translationJob: Job? = null

    /** Drives the auto-hide of the success card; separate from [translationJob] on purpose. */
    private var statusResetJob: Job? = null

    /**
     * Number of lyrics surfaces currently composed. Translation results are only applied
     * while this is greater than zero.
     */
    private var activeCompositions = 0
    private val isCompositionActive: Boolean
        get() = activeCompositions > 0

    // Cache translations in memory to avoid redundant API calls during a session.
    // Keyed by [getCacheKey] — the source text, mode and language — and only used as a
    // shortcut; the authoritative per-track copy lives in the database.
    private val translationCache = ConcurrentHashMap<String, List<String>>()

    // Map of language codes to full names for better AI understanding
    private val LanguageCodeToName =
        mapOf(
            "en" to "English",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "it" to "Italian",
            "pt" to "Portuguese",
            "ru" to "Russian",
            "ja" to "Japanese",
            "ko" to "Korean",
            "zh" to "Chinese",
            "ar" to "Arabic",
            "hi" to "Hindi",
            "bn" to "Bengali",
            "pa" to "Punjabi",
            "tr" to "Turkish",
            "vi" to "Vietnamese",
            "th" to "Thai",
            "id" to "Indonesian",
            "pl" to "Polish",
            "nl" to "Dutch",
            "sv" to "Swedish",
            "uk" to "Ukrainian",
        )

    fun setCompositionActive(active: Boolean) {
        activeCompositions = if (active) activeCompositions + 1 else (activeCompositions - 1).coerceAtLeast(0)
    }

    fun triggerManualTranslation() {
        _manualTrigger.tryEmit(Unit)
    }

    fun triggerClearTranslations() {
        _clearTranslationsTrigger.tryEmit(Unit)
        _hasActiveTranslations.value = false
        _statusSongId.value = null
    }

    fun clearTranslations(lyrics: LyricsEntity): LyricsEntity =
        lyrics.copy(
            translatedLyrics = "",
            translationLanguage = "",
            translationMode = "",
        )

    /** Drops the in-memory shortcut so the next run always re-queries the engine. */
    fun forgetInMemoryCache() {
        translationCache.clear()
    }

    fun cancelTranslation() {
        translationJob?.cancel()
        statusResetJob?.cancel()
        if (_status.value is TranslationStatus.Translating) {
            _status.value = TranslationStatus.Idle
        }
    }

    /**
     * Resets per-track translation state. Called when the visible track changes so a
     * previous track's "translations available" flag can never leak into a track that has
     * none, and so a stale status card disappears.
     */
    fun onTrackChanged(songId: String?) {
        cancelTranslation()
        _hasActiveTranslations.value = false
        _status.value = TranslationStatus.Idle
        _statusSongId.value = songId
    }

    private fun getCacheKey(
        text: String,
        mode: String,
        targetLanguage: String,
    ): String = "${text.hashCode()}_${mode}_${targetLanguage}"

    /**
     * Extracts whatever part of a streamed response is already usable.
     *
     * Providers are asked for structured output (`{"lines": ["…", "…"]}`), which streams
     * as one long line of JSON, so splitting on newlines — what this used to do — yielded
     * nothing until the very end. Instead the array is scanned for *closed* string
     * literals: each element becomes visible the moment its closing quote arrives, and a
     * half-received element is never shown.
     *
     * Newline-separated responses (models that ignore the schema) still work: the last,
     * possibly incomplete line is dropped.
     */
    private fun tryParsePartialTranslation(content: String): List<String> {
        if (content.isBlank()) return emptyList()

        val arrayStart = content.indexOf('[')
        if (arrayStart >= 0 && content.indexOf('"', arrayStart) >= 0) {
            return closedJsonStrings(content.substring(arrayStart + 1)).ifEmpty { emptyList() }
        }

        val complete = content.lines().dropLast(1).filter { it.isNotBlank() }
        return TranslationAlignment.stripUniformListNumbering(complete)
    }

    /** Closed `"…"` literals in [text], honouring backslash escapes. */
    private fun closedJsonStrings(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inString = false
        var escaped = false
        for (char in text) {
            when {
                escaped -> {
                    current.append(char)
                    escaped = false
                }

                char == '\\' && inString -> {
                    current.append(char)
                    escaped = true
                }

                char == '"' -> {
                    if (inString) result += current.toString() else current.setLength(0)
                    inString = !inString
                }

                inString -> current.append(char)
                // Anything outside a string (commas, whitespace, the closing bracket) ends
                // the run of values we care about.
                char == ']' -> return result.map(::unescapeJson)
            }
        }
        return result.map(::unescapeJson)
    }

    private fun unescapeJson(value: String): String =
        value
            .replace("\\n", "\n")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

    /**
     * Restores a persisted translation onto [lyrics], if and only if it matches the
     * requested language and mode.
     *
     * Returns true when translations were applied.
     */
    fun loadTranslationsFromDatabase(
        lyrics: List<LyricsEntry>,
        lyricsEntity: LyricsEntity?,
        targetLanguage: String,
        mode: String,
    ): Boolean {
        val targetIndices = TranslationAlignment.translatableIndices(lyrics)

        fun clearAll() {
            _hasActiveTranslations.value = false
            lyrics.forEach { it.translatedTextFlow.value = null }
        }

        if (lyricsEntity == null || lyricsEntity.translatedLyrics.isBlank() || targetIndices.isEmpty()) {
            clearAll()
            return false
        }

        // A stored translation is only valid for the exact language and mode it was made
        // for; anything else would show the wrong language under the originals.
        if (lyricsEntity.translationLanguage != targetLanguage || lyricsEntity.translationMode != mode) {
            clearAll()
            return false
        }

        val translated = TranslationAlignment.decode(lyricsEntity.translatedLyrics)
        val mapping = TranslationAlignment.mapOnto(targetIndices, translated)

        // Mark the pre-existing state as "no translations" before applying, so entries that
        // have no persisted counterpart end up blank rather than keeping a previous track's
        // text (the flows live on freshly parsed entries, but be defensive).
        lyrics.forEach { it.translatedTextFlow.value = null }
        mapping.forEach { (index, text) -> lyrics[index].translatedTextFlow.value = text }

        val applied = mapping.isNotEmpty()
        _hasActiveTranslations.value = applied
        if (applied) {
            // Seed the session cache so a re-translate after a restart is instant.
            val sourceText = targetIndices.joinToString("\n") { lyrics[it].text }
            translationCache[getCacheKey(sourceText, mode, targetLanguage)] = translated
        }
        return applied
    }

    /** Whether a translation already exists for this track/language/mode pair. */
    fun hasStoredTranslation(
        lyricsEntity: LyricsEntity?,
        targetLanguage: String,
        mode: String,
    ): Boolean =
        lyricsEntity != null &&
            lyricsEntity.translatedLyrics.isNotBlank() &&
            lyricsEntity.translationLanguage == targetLanguage &&
            lyricsEntity.translationMode == mode

    /**
     * Runs a translation.
     *
     * @param provider cloud provider name (`OpenRouter`, `DeepL`, …) — ignored by the
     *   on-device engine.
     * @param engine one of [TranslationEngine]. `AUTOMATIC` prefers the cloud when a key
     *   is configured and falls back to the on-device engine otherwise.
     * @param onDeviceTranslator flavour implementation; `null` disables the on-device path.
     */
    fun translateLyrics(
        lyrics: List<LyricsEntry>,
        targetLanguage: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        mode: String,
        scope: CoroutineScope,
        context: Context,
        provider: String = "OpenRouter",
        deeplApiKey: String = "",
        deeplFormality: String = "default",
        useStreaming: Boolean = true,
        songId: String = "",
        database: MusicDatabase? = null,
        systemPrompt: String = "",
        engine: String = TranslationEngine.AUTOMATIC,
        onDeviceTranslator: OnDeviceTranslator? = null,
        detectedSourceLanguage: String? = null,
    ) {
        translationJob?.cancel()
        _status.value = TranslationStatus.Translating
        _statusSongId.value = songId.ifBlank { null }

        // Clear existing translations to indicate re-translation
        lyrics.forEach { it.translatedTextFlow.value = null }

        val targetIndices = TranslationAlignment.translatableIndices(lyrics)
        if (targetIndices.isEmpty()) {
            _status.value = TranslationStatus.Error(context.getString(R.string.ai_error_no_lyrics))
            return
        }

        val cloudKeyConfigured = if (provider == "DeepL") deeplApiKey.isNotBlank() else apiKey.isNotBlank()
        val onDeviceAvailable = onDeviceTranslator?.isSupported == true

        val resolvedEngine =
            when (TranslationEngine.fromPreference(engine)) {
                TranslationEngine.ON_DEVICE -> TranslationEngine.ON_DEVICE
                TranslationEngine.CLOUD -> TranslationEngine.CLOUD
                // Automatic: never override a configured provider, but do not require a key
                // when the device can translate on its own.
                else -> if (cloudKeyConfigured || !onDeviceAvailable) TranslationEngine.CLOUD else TranslationEngine.ON_DEVICE
            }

        if (resolvedEngine == TranslationEngine.CLOUD && !cloudKeyConfigured) {
            _status.value = TranslationStatus.Error(context.getString(R.string.ai_error_api_key_required))
            return
        }
        if (resolvedEngine == TranslationEngine.ON_DEVICE && !onDeviceAvailable) {
            _status.value = TranslationStatus.Error(context.getString(R.string.lyrics_translation_on_device_unavailable))
            return
        }
        if (targetLanguage.isBlank()) {
            _status.value = TranslationStatus.Error(context.getString(R.string.ai_error_language_required))
            return
        }

        translationJob =
            scope.launch(Dispatchers.IO) {
                try {
                    val sourceText = targetIndices.joinToString("\n") { lyrics[it].text }
                    val cacheKey = getCacheKey(sourceText, mode, targetLanguage)

                    translationCache[cacheKey]?.let { cached ->
                        applyLines(
                            lyrics = lyrics,
                            targetIndices = targetIndices,
                            translated = cached,
                            songId = songId,
                            database = database,
                            targetLanguage = targetLanguage,
                            mode = mode,
                        )
                        finishSuccessfully(scope)
                        return@launch
                    }

                    val result =
                        when (resolvedEngine) {
                            TranslationEngine.ON_DEVICE ->
                                runOnDevice(
                                    context = context,
                                    translator = onDeviceTranslator!!,
                                    lines = targetIndices.map { lyrics[it].text },
                                    targetLanguage = targetLanguage,
                                    // ML Kit cannot detect the source, so the UI remembers
                                    // the last detected language across tracks.
                                    sourceLanguage = detectedSourceLanguage,
                                )

                            else ->
                                runInCloud(
                                    lyrics = lyrics,
                                    targetIndices = targetIndices,
                                    sourceText = sourceText,
                                    targetLanguage = targetLanguage,
                                    apiKey = apiKey,
                                    baseUrl = baseUrl,
                                    model = model,
                                    mode = mode,
                                    provider = provider,
                                    deeplApiKey = deeplApiKey,
                                    deeplFormality = deeplFormality,
                                    useStreaming = useStreaming,
                                    systemPrompt = systemPrompt,
                                )
                        }

                    result
                        .onSuccess { translatedLines ->
                            val normalized = TranslationAlignment.stripUniformListNumbering(translatedLines)
                            translationCache[cacheKey] = normalized
                            applyLines(
                                lyrics = lyrics,
                                targetIndices = targetIndices,
                                translated = normalized,
                                songId = songId,
                                database = database,
                                targetLanguage = targetLanguage,
                                mode = mode,
                                publish = isCompositionActive,
                            )
                            if (isCompositionActive) finishSuccessfully(scope)
                        }.onFailure { error ->
                            if (!isCompositionActive) return@onFailure
                            _status.value =
                                TranslationStatus.Error(
                                    error.message ?: context.getString(R.string.ai_error_unknown),
                                )
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (isCompositionActive) {
                        _status.value =
                            TranslationStatus.Error(
                                e.message ?: context.getString(R.string.ai_error_translation_failed),
                            )
                    }
                }
            }
    }

    /**
     * Hits the configured AI/DeepL provider. Streaming providers push partial results into
     * the lyric entries so lines appear as they arrive.
     */
    private suspend fun runInCloud(
        lyrics: List<LyricsEntry>,
        targetIndices: List<Int>,
        sourceText: String,
        targetLanguage: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        mode: String,
        provider: String,
        deeplApiKey: String,
        deeplFormality: String,
        useStreaming: Boolean,
        systemPrompt: String,
    ): Result<List<String>> {
        val fullLanguageName = displayNameFor(targetLanguage)

        if (provider == "DeepL") {
            Timber.d("Using DeepL for translation")
            return DeepLService.translate(
                text = sourceText,
                targetLanguage = targetLanguage,
                apiKey = deeplApiKey,
                formality = deeplFormality,
            )
        }

        if (useStreaming && provider != "Custom") {
            Timber.d("Using streaming for translation with provider: $provider")
            var translatedLines: List<String>? = null
            var hasError = false
            var errorMessage = ""
            val contentAccumulator = StringBuilder()

            OpenRouterStreamingService
                .streamTranslation(
                    text = sourceText,
                    targetLanguage = fullLanguageName,
                    apiKey = apiKey,
                    baseUrl = baseUrl,
                    model = model,
                    mode = mode,
                    customSystemPrompt = systemPrompt,
                ).collect { chunk ->
                    when (chunk) {
                        is OpenRouterStreamingService.StreamChunk.Content -> {
                            contentAccumulator.append(chunk.text)
                            val partial = tryParsePartialTranslation(contentAccumulator.toString())
                            if (partial.isNotEmpty()) {
                                TranslationAlignment
                                    .mapOnto(targetIndices, partial)
                                    .forEach { (index, text) -> lyrics[index].translatedTextFlow.value = text }
                                _status.value = TranslationStatus.Translating
                            }
                        }

                        is OpenRouterStreamingService.StreamChunk.Complete -> {
                            translatedLines = chunk.translatedLines
                        }

                        is OpenRouterStreamingService.StreamChunk.Error -> {
                            Timber.e("Streaming error: ${chunk.message}")
                            hasError = true
                            errorMessage = chunk.message
                        }
                    }
                }

            return when {
                hasError -> Result.failure(Exception(errorMessage))
                translatedLines != null -> Result.success(translatedLines!!)
                else -> Result.failure(Exception("No translation received"))
            }
        }

        return OpenRouterService.translate(
            text = sourceText,
            targetLanguage = fullLanguageName,
            apiKey = apiKey,
            baseUrl = baseUrl,
            model = model,
            mode = mode,
            customSystemPrompt = systemPrompt,
        )
    }

    /** Runs the on-device engine, converting its typed failures into user-facing errors. */
    private suspend fun runOnDevice(
        context: Context,
        translator: OnDeviceTranslator,
        lines: List<String>,
        targetLanguage: String,
        sourceLanguage: String?,
    ): Result<List<String>> {
        val resolvedSource =
            sourceLanguage?.takeIf { it.isNotBlank() }
                ?: translator.detectLanguage(lines.joinToString(" ").take(500))

        if (resolvedSource.isNullOrBlank()) {
            return Result.failure(Exception(context.getString(R.string.lyrics_translation_source_unknown)))
        }
        if (LanguageTags.isSameLanguage(resolvedSource, targetLanguage)) {
            // Already in the target language: echo the input instead of downloading models.
            return Result.success(lines)
        }

        return when (
            val result =
                translator.translateLines(
                    lines = lines,
                    targetLanguage = targetLanguage,
                    sourceLanguage = resolvedSource,
                )
        ) {
            is OnDeviceTranslationResult.Success -> Result.success(result.lines)
            is OnDeviceTranslationResult.Error -> {
                val message =
                    when (result.failure) {
                        OnDeviceFailure.UNAVAILABLE -> context.getString(R.string.lyrics_translation_on_device_unavailable)
                        OnDeviceFailure.NOT_READY -> context.getString(R.string.lyrics_translation_on_device_unavailable)
                        OnDeviceFailure.UNSUPPORTED_LANGUAGE -> context.getString(R.string.lyrics_translation_language_unsupported)
                        OnDeviceFailure.MODEL_DOWNLOAD -> context.getString(R.string.lyrics_translation_model_failed)
                        OnDeviceFailure.TRANSLATION ->
                            result.detail ?: context.getString(R.string.ai_error_translation_failed)
                    }
                Result.failure(Exception(message))
            }
        }
    }

    /**
     * Writes translated lines onto the entries and persists them against the track.
     *
     * Persistence stores the full translation (blanks included) so the reload path can map
     * by index without guessing.
     */
    /**
     * Publishes the result to the on-screen lyrics and, when [publish] is true, marks
     * translations as available.
     *
     * Persistence is *not* gated: a translation that finishes just as the user navigates
     * away from the lyrics pane is still worth caching, and the cache is what makes the
     * next open instant. Because the job is cancelled on track change, this can never
     * write one song's translation onto another's row.
     */
    private suspend fun applyLines(
        lyrics: List<LyricsEntry>,
        targetIndices: List<Int>,
        translated: List<String>,
        songId: String,
        database: MusicDatabase?,
        targetLanguage: String,
        mode: String,
        publish: Boolean = true,
    ) {
        val mapping = TranslationAlignment.mapOnto(targetIndices, translated)
        if (publish) {
            mapping.forEach { (index, text) -> lyrics[index].translatedTextFlow.value = text }
            _hasActiveTranslations.value = mapping.isNotEmpty()
        }

        if (songId.isBlank() || database == null) return

        try {
            val currentLyrics = database.lyrics(songId).first() ?: return
            // Store only the lines that map onto real entries, in order, so the persisted
            // blob has exactly one line per translatable entry.
            val persisted = targetIndices.mapNotNull { mapping[it] }
            database.query {
                upsert(
                    currentLyrics.copy(
                        translatedLyrics = TranslationAlignment.encode(persisted),
                        translationLanguage = targetLanguage,
                        translationMode = mode,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to save translated lyrics to database")
        }
    }

    /**
     * Marks the run as finished and schedules the success card to fade out.
     *
     * The delay lives in a detached coroutine rather than the translation job: the job
     * ends here, and `cancelTranslation()` (fired when the lyrics view is disposed) must
     * not leave the card stuck on screen.
     */
    private fun finishSuccessfully(scope: CoroutineScope) {
        _status.value = TranslationStatus.Success
        statusResetJob?.cancel()
        statusResetJob =
            scope.launch {
                delay(3000)
                if (_status.value is TranslationStatus.Success) {
                    _status.value = TranslationStatus.Idle
                }
            }
    }

    /** Full language name for prompts, with a graceful fall-back for regional tags. */
    fun displayNameFor(targetLanguage: String): String =
        LanguageCodeToName[targetLanguage]
            ?: LanguageCodeToName[LanguageTags.baseLanguage(targetLanguage)]
            ?: runCatching {
                Locale.forLanguageTag(targetLanguage).displayLanguage
                    .takeIf { it.isNotBlank() && !it.equals(targetLanguage, ignoreCase = true) }
            }.getOrNull()
            ?: targetLanguage

    sealed class TranslationStatus {
        data object Idle : TranslationStatus()

        data object Translating : TranslationStatus()

        data object Success : TranslationStatus()

        data class Error(
            val message: String,
        ) : TranslationStatus()
    }
}
