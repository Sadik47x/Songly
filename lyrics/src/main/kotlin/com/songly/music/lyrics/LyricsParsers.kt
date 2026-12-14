package com.songly.music.lyrics

import com.songly.music.core.model.LyricLine
import com.songly.music.core.model.LyricWord
import com.songly.music.core.model.LyricsDocument

/**
 * Pure Kotlin parsers for TTML (word-synced), Enhanced LRC, standard LRC, and plain lyrics.
 */
object LyricsParsers {

    private val lrcLineTagRegex = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val elrcWordTagRegex = Regex("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>([^<]*)")

    private val pTagRegex = Regex("<p\\b([^>]*)>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val spanTagRegex = Regex("<span\\b([^>]*)>(.*?)</span>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val attrRegex = Regex("([\\w:.-]+)\\s*=\\s*\"([^\"]*)\"")
    private val anyTagRegex = Regex("<[^>]+>")

    fun parseTtml(
        ttmlXml: String,
        trackId: String,
        providerName: String
    ): LyricsDocument? {
        if (!ttmlXml.contains("<p", ignoreCase = true)) return null
        val lines = mutableListOf<LyricLine>()

        for (pMatch in pTagRegex.findAll(ttmlXml)) {
            val pAttrs = parseAttrs(pMatch.groupValues[1])
            val pBody = pMatch.groupValues[2]
            val pBeginMs = parseTimestampMs(pAttrs["begin"]) ?: -1L
            val pEndMs = parseTimestampMs(pAttrs["end"]) ?: -1L

            val words = mutableListOf<LyricWord>()
            val textBuilder = StringBuilder()
            var embeddedTranslation: String? = null

            val spanMatches = spanTagRegex.findAll(pBody).toList()
            if (spanMatches.isNotEmpty()) {
                for (sMatch in spanMatches) {
                    val sAttrs = parseAttrs(sMatch.groupValues[1])
                    val role = sAttrs["ttm:role"] ?: sAttrs["role"]
                    val rawInner = unescapeXml(sMatch.groupValues[2].replace(anyTagRegex, ""))

                    if (role == "x-translation") {
                        if (rawInner.isNotBlank()) embeddedTranslation = rawInner.trim()
                        continue
                    }
                    if (role == "x-roman") continue

                    val begin = parseTimestampMs(sAttrs["begin"])
                    val end = parseTimestampMs(sAttrs["end"])
                    if (rawInner.isNotEmpty()) {
                        textBuilder.append(rawInner)
                        if (begin != null) {
                            words += LyricWord(
                                text = rawInner,
                                startMs = begin,
                                endMs = (end ?: (begin + 400L)).coerceAtLeast(begin)
                            )
                        }
                    }
                }
            } else {
                val stripped = unescapeXml(pBody.replace(anyTagRegex, " "))
                textBuilder.append(stripped)
            }

            val cleanText = textBuilder.toString().trim().replace(Regex("\\s+"), " ")
            val start = pBeginMs.takeIf { it >= 0L } ?: words.firstOrNull()?.startMs
            if (cleanText.isNotBlank() && start != null) {
                lines += LyricLine(
                    startMs = start,
                    text = cleanText,
                    translation = embeddedTranslation,
                    words = normalizeWordsSpacing(words, pEndMs)
                )
            }
        }

        if (lines.isEmpty()) return null
        return LyricsDocument(
            trackId = trackId,
            providerName = providerName,
            isSynced = true,
            lines = lines.sortedBy { it.startMs }
        )
    }

    fun parseLrc(
        lrcText: String,
        trackId: String,
        providerName: String
    ): LyricsDocument? {
        if (lrcText.isBlank()) return null
        val parsed = mutableListOf<LyricLine>()

        for (rawLine in lrcText.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val tagMatches = lrcLineTagRegex.findAll(trimmed).toList()
            if (tagMatches.isEmpty()) continue

            val lastTagEnd = tagMatches.last().range.last + 1
            val contentPart = trimmed.substring(lastTagEnd).trim()
            if (contentPart.isBlank()) continue

            val wordMatches = elrcWordTagRegex.findAll(contentPart).toList()
            val (plainLine, wordList) = if (wordMatches.isNotEmpty()) {
                val words = wordMatches.mapIndexed { idx, match ->
                    val startMs = groupsToMs(match.groupValues[1], match.groupValues[2], match.groupValues[3])
                    val nextStart = wordMatches.getOrNull(idx + 1)?.let {
                        groupsToMs(it.groupValues[1], it.groupValues[2], it.groupValues[3])
                    } ?: (startMs + 450L)
                    LyricWord(
                        text = match.groupValues[4],
                        startMs = startMs,
                        endMs = nextStart.coerceAtLeast(startMs)
                    )
                }.filter { it.text.isNotEmpty() }
                words.joinToString("") { it.text }.trim().replace(Regex("\\s+"), " ") to words
            } else {
                contentPart to emptyList()
            }

            if (plainLine.isBlank()) continue
            for (tag in tagMatches) {
                val startMs = groupsToMs(tag.groupValues[1], tag.groupValues[2], tag.groupValues[3])
                parsed += LyricLine(
                    startMs = startMs,
                    text = plainLine,
                    words = wordList
                )
            }
        }

        if (parsed.isEmpty()) return null
        return LyricsDocument(
            trackId = trackId,
            providerName = providerName,
            isSynced = true,
            lines = parsed.sortedBy { it.startMs }
        )
    }

    fun parsePlain(
        plainText: String,
        trackId: String,
        providerName: String
    ): LyricsDocument? {
        val lines = plainText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapIndexed { index, text ->
                LyricLine(startMs = index.toLong(), text = text)
            }
            .toList()
        if (lines.isEmpty()) return null
        return LyricsDocument(
            trackId = trackId,
            providerName = providerName,
            isSynced = false,
            lines = lines
        )
    }

    internal fun parseTimestampMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.trim()
        if (clean.endsWith("s", ignoreCase = true) && !clean.contains(":")) {
            val sec = clean.dropLast(1).toDoubleOrNull() ?: return null
            return (sec * 1000.0).toLong()
        }
        val parts = clean.split(":")
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            2 -> {
                val min = parts[0].toLongOrNull() ?: return null
                val sec = parts[1].toDoubleOrNull() ?: return null
                min * 60_000L + (sec * 1000.0).toLong()
            }
            3 -> {
                val hrs = parts[0].toLongOrNull() ?: return null
                val min = parts[1].toLongOrNull() ?: return null
                val sec = parts[2].toDoubleOrNull() ?: return null
                hrs * 3_600_000L + min * 60_000L + (sec * 1000.0).toLong()
            }
            else -> null
        }
    }

    private fun parseAttrs(attrString: String): Map<String, String> =
        attrRegex.findAll(attrString).associate { it.groupValues[1] to it.groupValues[2] }

    private fun unescapeXml(text: String): String =
        text.replace("&amp;", "&")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private fun groupsToMs(minStr: String, secStr: String, fracStr: String): Long {
        val min = minStr.toLongOrNull() ?: 0L
        val sec = secStr.toLongOrNull() ?: 0L
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1000L + ms
    }

    private fun normalizeWordsSpacing(words: List<LyricWord>, paragraphEndMs: Long): List<LyricWord> {
        if (words.isEmpty()) return emptyList()
        return words.mapIndexed { idx, word ->
            val end = if (word.endMs > word.startMs) {
                word.endMs
            } else {
                words.getOrNull(idx + 1)?.startMs
                    ?: paragraphEndMs.takeIf { it > word.startMs }
                    ?: (word.startMs + 350L)
            }
            word.copy(endMs = end.coerceAtLeast(word.startMs))
        }
    }
}
