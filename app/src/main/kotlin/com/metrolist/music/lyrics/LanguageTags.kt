/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

/**
 * Normalises the app's BCP-47 language preferences into the bare language codes that
 * on-device translation models are keyed by.
 *
 * The settings list carries regional variants (`en-GB`, `es-419`, `pt-BR`, `zh-TW`, …)
 * because cloud providers honour them, but on-device models are per-language. ML Kit
 * itself is not referenced here so this stays unit-testable on a plain JVM.
 */
object LanguageTags {
    /**
     * Legacy ISO 639 codes that Android's Locale can still produce but which modern
     * language tags have replaced. Cloud engines accept either; stricter consumers
     * (and `Locale`-derived tags) only accept the modern spelling.
     */
    private val legacyAliases =
        mapOf(
            "iw" to "he",
            "in" to "id",
            "ji" to "yi",
            "jw" to "jv",
        )

    /**
     * Regional variants whose "base" language differs from the naive first subtag.
     * `zh-CN`/`zh-TW`/`zh-HK` all resolve to Mandarin `zh`, `es-419` to `es`.
     */
    private val regionalBase =
        mapOf(
            "zh-cn" to "zh",
            "zh-tw" to "zh",
            "zh-hk" to "zh",
            "zh-hant" to "zh",
            "zh-hans" to "zh",
            "es-419" to "es",
            "pt-br" to "pt",
            "pt-pt" to "pt",
        )

    /**
     * Returns the bare language subtag for [tag], e.g. `en-GB` → `en`, `zh-TW` → `zh`.
     * Unknown or blank input is returned unchanged (lowercased) so callers can decide.
     */
    fun baseLanguage(tag: String): String {
        val normalized = tag.trim().replace('_', '-').lowercase()
        if (normalized.isEmpty()) return normalized
        regionalBase[normalized]?.let { return it }
        val primary = normalized.substringBefore('-')
        return legacyAliases[primary] ?: primary
    }

    /** True when both tags refer to the same language and translating would be a no-op. */
    fun isSameLanguage(first: String, second: String): Boolean =
        baseLanguage(first).isNotEmpty() && baseLanguage(first) == baseLanguage(second)
}
