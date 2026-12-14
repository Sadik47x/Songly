package com.songly.music.lyrics

import com.songly.music.core.model.LyricLine
import com.songly.music.core.model.LyricsDocument

/**
 * Pure frame calculator for line-synced & word-by-word karaoke lyrics.
 */
object LyricsSyncEngine {

    data class SyncFrame(
        val activeLineIndex: Int,
        val nextLineIndex: Int,
        val activeLine: LyricLine?,
        val nextLine: LyricLine?,
        val effectivePositionMs: Long
    )

    fun computeFrame(
        document: LyricsDocument?,
        positionMs: Long,
        offsetMs: Long = 0L
    ): SyncFrame {
        if (document == null || document.lines.isEmpty()) {
            return SyncFrame(-1, -1, null, null, positionMs)
        }
        val lines = document.lines
        val effectivePos = (positionMs + offsetMs).coerceAtLeast(0L)

        if (!document.isSynced) {
            return SyncFrame(
                activeLineIndex = 0,
                nextLineIndex = if (lines.size > 1) 1 else -1,
                activeLine = lines.first(),
                nextLine = lines.getOrNull(1),
                effectivePositionMs = effectivePos
            )
        }

        // Binary search last line whose startMs <= effectivePos
        var low = 0
        var high = lines.lastIndex
        var activeIdx = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startMs <= effectivePos) {
                activeIdx = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }

        val nextIdx = (activeIdx + 1).takeIf { it in lines.indices } ?: -1
        return SyncFrame(
            activeLineIndex = activeIdx,
            nextLineIndex = nextIdx,
            activeLine = lines.getOrNull(activeIdx),
            nextLine = lines.getOrNull(nextIdx),
            effectivePositionMs = effectivePos
        )
    }

    /**
     * Returns 0f..1f fill progress for word [wordIndex] at [effectivePositionMs].
     */
    fun wordProgress(line: LyricLine, wordIndex: Int, effectivePositionMs: Long): Float {
        val word = line.words.getOrNull(wordIndex) ?: return 0f
        if (effectivePositionMs <= word.startMs) return 0f
        if (effectivePositionMs >= word.endMs) return 1f
        val span = (word.endMs - word.startMs).coerceAtLeast(1L)
        return ((effectivePositionMs - word.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
}
