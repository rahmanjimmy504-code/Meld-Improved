/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Google ML Kit on-device translation.
 *
 * Behaviour worth knowing:
 *
 *  * Models are **per language** and ~30 MB each, fetched from Play Services on first
 *    use. Model download is restricted to unmetered networks; if the user is on mobile
 *    data the call fails with [OnDeviceFailure.MODEL_DOWNLOAD] rather than eating their
 *    allowance.
 *  * ML Kit cannot auto-detect the source language, so the caller supplies one.
 *  * Translation to and from English is the strongest path; other pairs pivot through
 *    English internally, which is slower and slightly lossier.
 *  * Each translator client holds native resources, so clients are created per call and
 *    always closed.
 */
class MlKitOnDeviceTranslator(
    private val context: Context,
) : OnDeviceTranslator {
    override val isSupported: Boolean
        get() =
            com.metrolist.music.BuildConfig.OFFLINE_TRANSLATION_AVAILABLE &&
                GoogleApiAvailability
                    .getInstance()
                    .isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    override suspend fun translateLines(
        lines: List<String>,
        targetLanguage: String,
        sourceLanguage: String,
    ): OnDeviceTranslationResult {
        if (!isSupported) {
            return OnDeviceTranslationResult.Error(OnDeviceFailure.NOT_READY)
        }
        if (lines.isEmpty()) return OnDeviceTranslationResult.Success(emptyList())

        val source = TranslateLanguage.fromLanguageTag(LanguageTags.baseLanguage(sourceLanguage))
        val target = TranslateLanguage.fromLanguageTag(LanguageTags.baseLanguage(targetLanguage))

        if (source == null || target == null) {
            return OnDeviceTranslationResult.Error(
                OnDeviceFailure.UNSUPPORTED_LANGUAGE,
                "${LanguageTags.baseLanguage(sourceLanguage)}->${LanguageTags.baseLanguage(targetLanguage)}",
            )
        }
        // Nothing to do: the lyrics are already in the requested language. Reporting
        // success with the input echoed back avoids a 30 MB download for a no-op.
        if (source == target) return OnDeviceTranslationResult.Success(lines)

        val options =
            TranslatorOptions
                .Builder()
                .setSourceLanguage(source)
                .setTargetLanguage(target)
                .build()
        val translator = Translation.getClient(options)

        return try {
            val conditions = DownloadConditions.Builder().requireWifi().build()
            Tasks.await(translator.downloadModelIfNeeded(conditions))

            val result = ArrayList<String>(lines.size)
            for (line in lines) {
                // Translate blanks to blanks so the output always has one entry per input
                // line — the caller maps back by index.
                result += if (line.isBlank()) "" else Tasks.await(translator.translate(line))
            }
            OnDeviceTranslationResult.Success(TranslationAlignment.stripUniformListNumbering(result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "On-device translation failed")
            // ML Kit reports both download and inference problems as generic exceptions;
            // the message is the only signal we get.
            val message = e.message.orEmpty()
            val failure =
                if (message.contains("download", ignoreCase = true) ||
                    message.contains("model", ignoreCase = true)
                ) {
                    OnDeviceFailure.MODEL_DOWNLOAD
                } else {
                    OnDeviceFailure.TRANSLATION
                }
            OnDeviceTranslationResult.Error(failure, message.ifBlank { null })
        } finally {
            runCatching { translator.close() }.let { }
        }
    }

    override suspend fun detectLanguage(text: String): String? {
        if (!isSupported || text.isBlank()) return null
        val identifier = LanguageIdentification.getClient()
        return try {
            val tag = Tasks.await(identifier.identifyLanguage(text))
            // ML Kit returns "und" when it cannot decide.
            tag.takeIf { it.isNotBlank() && it != "und" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "On-device language identification failed")
            null
        } finally {
            runCatching { identifier.close() }.let { }
        }
    }

    private companion object {
        const val TAG = "MlKitTranslator"
    }
}

