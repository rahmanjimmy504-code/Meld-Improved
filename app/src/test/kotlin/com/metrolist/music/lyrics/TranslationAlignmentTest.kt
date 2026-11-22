package com.metrolist.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the line-by-line mapping between lyric entries and the translation blob stored
 * in `LyricsEntity.translatedLyrics`.
 *
 * The previous implementation consumed translations positionally over *all* entries while
 * only producing them for non-blank ones, so the first blank line shifted every later
 * translation by one. That is silent and permanent — the wrong text is persisted — so it
 * gets explicit coverage.
 */
class TranslationAlignmentTest {
    private fun entries(vararg texts: String): List<LyricsEntry> =
        texts.mapIndexed { index, text -> LyricsEntry(index * 1000L, text) }

    @Test
    fun `translatable indices skip blank entries`() {
        val lines = entries("one", "", "two", "  ", "three")
        assertEquals(listOf(0, 2, 4), TranslationAlignment.translatableIndices(lines))
    }

    @Test
    fun `mapOnto never assigns a translation to a blank entry`() {
        val lines = entries("one", "", "two")
        val indices = TranslationAlignment.translatableIndices(lines)
        val mapping = TranslationAlignment.mapOnto(indices, listOf("uno", "dos"))

        assertEquals(2, mapping.size)
        assertEquals("uno", mapping[0])
        assertEquals("dos", mapping[2])
        assertFalse("blank entry must not receive a translation", mapping.containsKey(1))
    }

    @Test
    fun `encoding and decoding round-trips including blanks`() {
        val original = listOf("uno", "", "dos", "tres")
        val encoded = TranslationAlignment.encode(original)
        assertEquals(original, TranslationAlignment.decode(encoded))
    }

    @Test
    fun `decode ignores a single trailing newline`() {
        assertEquals(listOf("uno", "dos"), TranslationAlignment.decode("uno\ndos\n"))
        assertEquals(emptyList<String>(), TranslationAlignment.decode(""))
        assertEquals(emptyList<String>(), TranslationAlignment.decode(null))
    }

    @Test
    fun `too few translations leave the tail blank instead of shifting`() {
        val lines = entries("one", "two", "three")
        val indices = TranslationAlignment.translatableIndices(lines)
        val mapping = TranslationAlignment.mapOnto(indices, listOf("uno"))

        assertEquals(mapOf(0 to "uno"), mapping)
        assertFalse(mapping.containsKey(1))
        assertFalse(mapping.containsKey(2))
    }

    @Test
    fun `extra translations are dropped rather than overflowing`() {
        val lines = entries("one", "two")
        val indices = TranslationAlignment.translatableIndices(lines)
        val mapping = TranslationAlignment.mapOnto(indices, listOf("uno", "dos", "tres"))
        assertEquals(2, mapping.size)
    }

    @Test
    fun `uniform list numbering is stripped`() {
        val result =
            TranslationAlignment.stripUniformListNumbering(
                listOf("1. uno", "2. dos", "3. tres"),
            )
        assertEquals(listOf("uno", "dos", "tres"), result)
    }

    @Test
    fun `uniform line labels are stripped`() {
        val result =
            TranslationAlignment.stripUniformListNumbering(
                listOf("Line 1: uno", "Line 2: dos"),
            )
        assertEquals(listOf("uno", "dos"), result)
    }

    @Test
    fun `a translation that genuinely starts with a dash is preserved`() {
        // Only some lines start with a dash, so this is not list numbering.
        val lines = listOf("- uno y dos", "tres", "- cuatro")
        assertEquals(lines, TranslationAlignment.stripUniformListNumbering(lines))
    }

    @Test
    fun `single line translations are never treated as bullet lists`() {
        val lines = listOf("- solo una linea")
        assertEquals(lines, TranslationAlignment.stripUniformListNumbering(lines))
    }

    @Test
    fun `entries that already look like numbered lyrics keep their numbers`() {
        // A lyric that is itself a numbered list would be ruined by blanket stripping;
        // this documents the known trade-off of the uniform-prefix heuristic.
        val lines = listOf("1. uno", "2. dos")
        assertEquals(listOf("uno", "dos"), TranslationAlignment.stripUniformListNumbering(lines))
    }

    @Test
    fun `completeness requires one translation per translatable entry`() {
        val indices = listOf(0, 1, 2)
        assertTrue(TranslationAlignment.isComplete("a\nb\nc", indices))
        assertFalse(TranslationAlignment.isComplete("a\nb", indices))
        assertFalse(TranslationAlignment.isComplete("", indices))
        assertFalse(TranslationAlignment.isComplete("a", emptyList()))
    }
}
