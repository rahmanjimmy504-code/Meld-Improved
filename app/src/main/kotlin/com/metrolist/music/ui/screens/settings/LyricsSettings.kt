/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.metrolist.music.BuildConfig
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.constants.AiProviderKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DefaultTranslateLanguage
import com.metrolist.music.constants.LYRICS_ENGINE_AUTOMATIC
import com.metrolist.music.constants.LYRICS_ENGINE_CLOUD
import com.metrolist.music.constants.LYRICS_ENGINE_ON_DEVICE
import com.metrolist.music.constants.LanguageCodeToName
import com.metrolist.music.constants.LyricsShowTranslationsKey
import com.metrolist.music.constants.LyricsTranslationEngineKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.TranslateLanguageKey
import com.metrolist.music.ui.component.EnumDialog
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference

/**
 * Settings → Lyrics.
 *
 * Holds everything about *what* lyrics look like and *how* translation happens, leaving
 * Settings → AI to deal with provider credentials. Keeping the target language here (next
 * to romanization) matches how users think about it: it is a lyrics preference, not an AI
 * one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSettings(navController: NavController) {
    var showTranslations by rememberPreference(LyricsShowTranslationsKey, false)
    var translationEngine by rememberPreference(LyricsTranslationEngineKey, LYRICS_ENGINE_AUTOMATIC)
    var targetLanguage by rememberPreference(TranslateLanguageKey, DefaultTranslateLanguage)

    // Read-only, used to describe what "Automatic" will actually do.
    val openRouterApiKey by rememberPreference(OpenRouterApiKey, "")
    val deeplApiKey by rememberPreference(DeeplApiKey, "")
    val aiProvider by rememberPreference(AiProviderKey, "OpenRouter")

    val cloudKeyConfigured =
        if (aiProvider == "DeepL") deeplApiKey.isNotBlank() else openRouterApiKey.isNotBlank()

    // Mirrors BuildConfig.OFFLINE_TRANSLATION_AVAILABLE; izzy has no ML Kit at all.
    val onDeviceBuiltIn = BuildConfig.OFFLINE_TRANSLATION_AVAILABLE

    var showEngineDialog by rememberSaveable { mutableStateOf(false) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }

    val engineValues =
        buildList {
            add(LYRICS_ENGINE_AUTOMATIC)
            add(LYRICS_ENGINE_CLOUD)
            if (onDeviceBuiltIn) add(LYRICS_ENGINE_ON_DEVICE)
        }

    @Composable
    fun engineLabel(engine: String): String =
        when (engine) {
            LYRICS_ENGINE_CLOUD -> stringResource(R.string.lyrics_engine_cloud)
            LYRICS_ENGINE_ON_DEVICE -> stringResource(R.string.lyrics_engine_on_device)
            else -> stringResource(R.string.lyrics_engine_automatic)
        }

    @Composable
    fun engineDescription(engine: String): String =
        when (engine) {
            // Spell out what Automatic resolves to right now, so the setting is never a
            // mystery box.
            LYRICS_ENGINE_AUTOMATIC ->
                if (cloudKeyConfigured) {
                    stringResource(R.string.lyrics_engine_cloud_desc)
                } else if (onDeviceBuiltIn) {
                    stringResource(R.string.lyrics_engine_on_device_desc)
                } else {
                    stringResource(R.string.lyrics_translation_need_key)
                }

            LYRICS_ENGINE_CLOUD -> stringResource(R.string.lyrics_engine_cloud_desc)
            LYRICS_ENGINE_ON_DEVICE -> stringResource(R.string.lyrics_engine_on_device_desc)
            else -> engine
        }

    if (showEngineDialog) {
        EnumDialog(
            onDismiss = { showEngineDialog = false },
            onSelect = {
                translationEngine = it
                showEngineDialog = false
            },
            title = stringResource(R.string.lyrics_translation_engine),
            current = translationEngine,
            values = engineValues,
            valueText = { engineLabel(it) },
            valueDescription = { engineDescription(it) },
        )
    }

    if (showLanguageDialog) {
        EnumDialog(
            onDismiss = { showLanguageDialog = false },
            onSelect = {
                targetLanguage = it
                showLanguageDialog = false
            },
            title = stringResource(R.string.lyrics_target_language),
            current = targetLanguage,
            values = LanguageCodeToName.keys.sortedBy { LanguageCodeToName[it] },
            valueText = { LanguageCodeToName[it] ?: it },
        )
    }

    Column(
        Modifier
            .windowInsetsPadding(LocalPlayerAwareWindowInsets.current)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(16.dp))

        Material3SettingsGroup(
            title = stringResource(R.string.lyrics_translation),
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.translate),
                        title = { Text(stringResource(R.string.lyrics_show_translations)) },
                        description = { Text(stringResource(R.string.lyrics_show_translations_desc)) },
                        trailingContent = {
                            Switch(
                                checked = showTranslations,
                                onCheckedChange = { showTranslations = it },
                                thumbContent = {
                                    Icon(
                                        painter =
                                            painterResource(
                                                id = if (showTranslations) R.drawable.check else R.drawable.close,
                                            ),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize),
                                    )
                                },
                            )
                        },
                        onClick = { showTranslations = !showTranslations },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.language),
                        title = { Text(stringResource(R.string.lyrics_target_language)) },
                        description = {
                            Text(
                                LanguageCodeToName[targetLanguage]
                                    ?: com.metrolist.music.lyrics.LyricsTranslationHelper.displayNameFor(targetLanguage),
                            )
                        },
                        onClick = { showLanguageDialog = true },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.settings),
                        title = { Text(stringResource(R.string.lyrics_translation_engine)) },
                        description = { Text(engineDescription(translationEngine)) },
                        onClick = { showEngineDialog = true },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.key),
                        title = { Text(stringResource(R.string.lyrics_translation_ai_settings)) },
                        description = {
                            Text(
                                if (cloudKeyConfigured) {
                                    stringResource(R.string.ai_provider)
                                } else {
                                    stringResource(R.string.lyrics_translation_need_key)
                                },
                            )
                        },
                        onClick = { navController.navigate("settings/ai") },
                    ),
                ),
        )
    }

    TopAppBar(
        title = { Text(stringResource(R.string.lyrics_translation)) },
        navigationIcon = {
            IconButton(
                onClick = navController::navigateUp,
                onLongClick = navController::backToMain,
            ) {
                Icon(
                    painterResource(R.drawable.arrow_back),
                    contentDescription = null,
                )
            }
        },
    )
}
