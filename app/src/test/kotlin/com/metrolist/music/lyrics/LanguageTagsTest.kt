package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * On-device models are keyed by bare language code, while the settings list stores regional
 * variants. Getting this mapping wrong turns into "language not available" errors or, worse,
 * a silent ~30 MB download for the wrong language.
 */
class LanguageTagsTest {
    @Test
    fun `regional variants collapse to their base language`() {
        assertEquals("en", LanguageTags.baseLanguage("en-GB"))
        assertEquals("en", LanguageTags.baseLanguage("en"))
        assertEquals("es", LanguageTags.baseLanguage("es-419"))
        assertEquals("pt", LanguageTags.baseLanguage("pt-BR"))
        assertEquals("pt", LanguageTags.baseLanguage("pt-PT"))
        assertEquals("fr", LanguageTags.baseLanguage("fr-CA"))
    }

    @Test
    fun `all chinese variants resolve to zh`() {
        listOf("zh-CN", "zh-TW", "zh-HK", "zh-Hant", "zh-Hans", "zh").forEach { tag ->
            assertEquals("zh for $tag", "zh", LanguageTags.baseLanguage(tag))
        }
    }

    @Test
    fun `underscores are accepted`() {
        assertEquals("en", LanguageTags.baseLanguage("en_GB"))
    }

    @Test
    fun `legacy codes are modernised`() {
        assertEquals("he", LanguageTags.baseLanguage("iw"))
        assertEquals("id", LanguageTags.baseLanguage("in"))
    }

    @Test
    fun `blank input is returned as-is so callers can detect it`() {
        assertEquals("", LanguageTags.baseLanguage(""))
        assertEquals("", LanguageTags.baseLanguage("   "))
    }

    @Test
    fun `same language detection ignores region`() {
        assertTrue(LanguageTags.isSameLanguage("en-GB", "en"))
        assertTrue(LanguageTags.isSameLanguage("pt-BR", "pt-PT"))
        assertFalse(LanguageTags.isSameLanguage("en", "es"))
    }

    @Test
    fun `blank languages are never considered the same`() {
        assertFalse(LanguageTags.isSameLanguage("", ""))
    }
}
