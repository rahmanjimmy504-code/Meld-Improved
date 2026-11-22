/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

/**
 * Maps the flat, newline-separated translation blob stored in
 * [com.metrolist.music.db.entities.LyricsEntity.translatedLyrics] back onto the lyric
 * entries it was produced from.
 *
 * The old implementation had three problems that all showed up as "every line after
 * some point is translated with the wrong text":
 *
 *  1. **Blank entries shifted the mapping.** Translations are only produced for non-blank
 *     lines, but the reload path walked *all* entries while consuming the translation
 *     list in order, so the first blank lyric line consumed a translation that belonged
 *     to the next line. Here the caller passes the same index list it produced the
 *     translations from, and blanks are never consumed.
 *  2. **Streaming and persisted parses disagreed.** The streaming path stripped `1. `,
 *     `Line 1: ` and `- ` prefixes; the reload path did not. A translation that
 *     genuinely starts with a dash was therefore mangled live and then rendered
 *     differently after a restart. Prefix stripping is now a single function that only
 *     applies when *every* line carries the same numbering scheme.
 *  3. **Too few lines silently shifted the tail.** Lines were mapped greedily, so a short
 *     response put translations on the wrong entries. Under-supply now leaves the tail
 *     blank instead of guessing.
 */
object TranslationAlignment {
    /**
     * Joins translated lines into the string persisted in the database.
     *
     * The format is deliberately plain: one translated line per source line, no
     * separators to escape, blanks preserved so indices line up on reload.
     */
    fun encode(lines: List<String>): String = lines.joinToString("\n")

    /**
     * Splits a persisted blob back into lines.
     *
     * Unlike the old code this does not drop blanks: they occupy positions that the
     * caller's index mapping depends on. A trailing newline is not treated as an extra
     * empty line, which keeps round-tripping stable.
     */
    fun decode(encoded: String?): List<String> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return encoded.removeSuffix("\n").split("\n")
    }

    /**
     * Removes list numbering that a model added on top of the requested output.
     *
     * Only applied when every non-blank line carries the *same* kind of numbering, so
     * a translation that legitimately begins with `-` or `1.` is left alone.
     */
    fun stripUniformListNumbering(lines: List<String>): List<String> {
        val nonBlank = lines.filter { it.isNotBlank() }
        if (nonBlank.isEmpty()) return lines

        val numberedPattern = Regex("""^\s*\d{1,3}[.)]\s+""")
        val labelledPattern = Regex("""^\s*line\s+\d{1,3}\s*:\s*""", RegexOption.IGNORE_CASE)
        val bulletPattern = Regex("""^\s*[-*•]\s+""")

        val pattern =
            when {
                nonBlank.all { numberedPattern.containsMatchIn(it) } -> numberedPattern
                nonBlank.all { labelledPattern.containsMatchIn(it) } -> labelledPattern
                // A single-line "translation" is not a list, so never strip bullets from it.
                nonBlank.size > 1 && nonBlank.all { bulletPattern.containsMatchIn(it) } -> bulletPattern
                else -> return lines
            }

        return lines.map { line ->
            if (line.isBlank()) line else line.replaceFirst(pattern, "")
        }
    }

    /**
     * Fits [translated] onto [targetIndices] (positions in the lyric-entry list whose text
     * is non-blank, in order).
     *
     * Returns a map of lyric-entry index → translated text. Extra translations beyond the
     * available entries are dropped; missing ones are simply absent, never guessed.
     */
    fun mapOnto(
        targetIndices: List<Int>,
        translated: List<String>,
    ): Map<Int, String> {
        if (targetIndices.isEmpty() || translated.isEmpty()) return emptyMap()
        val usable = minOf(targetIndices.size, translated.size)
        val result = LinkedHashMap<Int, String>(usable)
        for (position in 0 until usable) {
            result[targetIndices[position]] = translated[position]
        }
        return result
    }

    /**
     * Indices of [entries] that translation should run on, matching the order used by the
     * cloud providers (`text.isNotBlank()`).
     */
    fun translatableIndices(entries: List<LyricsEntry>): List<Int> =
        entries.indices.filter { entries[it].text.isNotBlank() }

    /** True when [encoded] holds a translation for every entry in [targetIndices]. */
    fun isComplete(encoded: String?, targetIndices: List<Int>): Boolean {
        if (targetIndices.isEmpty()) return false
        return decode(encoded).count { it.isNotBlank() } >= targetIndices.size
    }
}
