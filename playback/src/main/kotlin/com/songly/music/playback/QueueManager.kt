package com.songly.music.playback

import com.songly.music.core.model.RepeatMode
import com.songly.music.core.model.Track
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure, testable playback queue manager supporting non-destructive shuffle and Flow snapshots.
 */
@Singleton
class QueueManager @Inject constructor() {

    data class Snapshot(
        val tracks: List<Track>,
        val currentIndex: Int,
        val shuffleEnabled: Boolean,
        val repeatMode: RepeatMode
    )

    data class State(
        val tracks: List<Track> = emptyList(),
        val currentIndex: Int = -1,
        val shuffleEnabled: Boolean = false,
        val repeatMode: RepeatMode = RepeatMode.OFF
    ) {
        val currentTrack: Track?
            get() = tracks.getOrNull(currentIndex)
    }

    private var originalOrder: List<Track> = emptyList()
    private var snapshot: Snapshot? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) {
            originalOrder = emptyList()
            _state.value = _state.value.copy(tracks = emptyList(), currentIndex = -1)
            return
        }
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        originalOrder = tracks
        val current = tracks[safeIdx]
        val ordered = if (_state.value.shuffleEnabled) {
            listOf(current) + tracks.filterIndexed { i, _ -> i != safeIdx }.shuffled()
        } else {
            tracks
        }
        val resolvedIdx = if (_state.value.shuffleEnabled) 0 else safeIdx
        _state.value = _state.value.copy(tracks = ordered, currentIndex = resolvedIdx)
    }

    fun selectIndex(index: Int): Track? {
        val list = _state.value.tracks
        if (index !in list.indices) return null
        _state.value = _state.value.copy(currentIndex = index)
        return list[index]
    }

    fun enqueueNext(track: Track) {
        val curr = _state.value
        if (curr.tracks.isEmpty()) {
            setQueue(listOf(track), 0)
            return
        }
        val insertAt = (curr.currentIndex + 1).coerceIn(0, curr.tracks.size)
        val updated = curr.tracks.toMutableList().apply { add(insertAt, track) }
        val currTrack = curr.currentTrack
        val origMutable = originalOrder.toMutableList()
        val origAnchor = currTrack?.let { ct -> origMutable.indexOfFirst { it.id == ct.id } } ?: -1
        if (origAnchor >= 0) {
            origMutable.add((origAnchor + 1).coerceIn(0, origMutable.size), track)
        } else {
            origMutable.add(track)
        }
        originalOrder = origMutable
        _state.value = curr.copy(tracks = updated)
    }

    fun removeAt(index: Int) {
        val curr = _state.value
        if (index !in curr.tracks.indices) return
        val removed = curr.tracks[index]
        val updated = curr.tracks.toMutableList().apply { removeAt(index) }
        originalOrder = originalOrder.filterNot { it.id == removed.id }
        val newIndex = when {
            updated.isEmpty() -> -1
            index < curr.currentIndex -> curr.currentIndex - 1
            index == curr.currentIndex -> curr.currentIndex.coerceAtMost(updated.lastIndex)
            else -> curr.currentIndex
        }
        _state.value = curr.copy(tracks = updated, currentIndex = newIndex)
    }

    fun moveItem(fromIndex: Int, toIndex: Int) {
        val curr = _state.value
        if (fromIndex !in curr.tracks.indices ||
            toIndex !in curr.tracks.indices ||
            fromIndex == toIndex
        ) {
            return
        }
        val updated = curr.tracks.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        val newIndex = when {
            curr.currentIndex == fromIndex -> toIndex
            fromIndex < curr.currentIndex && toIndex >= curr.currentIndex -> curr.currentIndex - 1
            fromIndex > curr.currentIndex && toIndex <= curr.currentIndex -> curr.currentIndex + 1
            else -> curr.currentIndex
        }
        if (!curr.shuffleEnabled) {
            originalOrder = updated
        }
        _state.value = curr.copy(tracks = updated, currentIndex = newIndex)
    }

    /**
     * Appends deduplicated tracks (filtering existing IDs, normalized keys, and excluded keys)
     * to the active queue without disturbing the current playback index.
     */
    fun appendTracks(candidates: List<Track>, excludedKeys: Set<String> = emptySet()): List<Track> {
        if (candidates.isEmpty()) return emptyList()
        val curr = _state.value
        if (curr.tracks.isEmpty()) {
            val seenIds = HashSet<String>()
            val seenKeys = HashSet<String>()
            val filtered = ArrayList<Track>(candidates.size)
            for (track in candidates) {
                val key = track.normalizedKey
                if (key in excludedKeys || track.id in seenIds || key in seenKeys) continue
                seenIds.add(track.id)
                seenKeys.add(key)
                filtered.add(track)
            }
            if (filtered.isNotEmpty()) {
                setQueue(filtered, 0)
            }
            return filtered
        }

        val seenIds = curr.tracks.mapTo(HashSet()) { it.id }
        val seenKeys = curr.tracks.mapTo(HashSet()) { it.normalizedKey }
        val added = ArrayList<Track>()
        for (track in candidates) {
            val key = track.normalizedKey
            if (key in excludedKeys || track.id in seenIds || key in seenKeys) continue
            seenIds.add(track.id)
            seenKeys.add(key)
            added.add(track)
        }
        if (added.isEmpty()) return emptyList()
        originalOrder = originalOrder + added
        _state.value = curr.copy(tracks = curr.tracks + added)
        return added
    }

    fun toggleShuffle(): Boolean {
        val curr = _state.value
        val nextShuffle = !curr.shuffleEnabled
        val currentTrack = curr.currentTrack
        val reordered = if (nextShuffle) {
            if (currentTrack != null) {
                listOf(currentTrack) + curr.tracks.filter { it.id != currentTrack.id }.shuffled()
            } else {
                curr.tracks.shuffled()
            }
        } else {
            originalOrder.ifEmpty { curr.tracks }
        }
        val nextIndex = currentTrack?.let { t ->
            reordered.indexOfFirst { it.id == t.id }.takeIf { it >= 0 } ?: 0
        } ?: if (reordered.isNotEmpty()) 0 else -1

        _state.value = curr.copy(
            tracks = reordered,
            currentIndex = nextIndex,
            shuffleEnabled = nextShuffle
        )
        return nextShuffle
    }

    fun cycleRepeat(): RepeatMode {
        val next = when (_state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        _state.value = _state.value.copy(repeatMode = next)
        return next
    }

    fun saveSnapshot() {
        val curr = _state.value
        if (curr.tracks.isEmpty()) return
        snapshot = Snapshot(
            tracks = curr.tracks,
            currentIndex = curr.currentIndex,
            shuffleEnabled = curr.shuffleEnabled,
            repeatMode = curr.repeatMode
        )
    }

    fun hasSnapshot(): Boolean = snapshot != null

    fun restoreSnapshot(): Snapshot? {
        val saved = snapshot ?: return null
        originalOrder = saved.tracks
        _state.value = State(
            tracks = saved.tracks,
            currentIndex = saved.currentIndex,
            shuffleEnabled = saved.shuffleEnabled,
            repeatMode = saved.repeatMode
        )
        snapshot = null
        return saved
    }
}
