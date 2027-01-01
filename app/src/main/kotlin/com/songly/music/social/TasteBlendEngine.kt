package com.songly.music.social

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TasteSignature(
    val ownerHandle: String = "",
    val topArtists: List<String> = emptyList(),
    val topTrackKeys: List<String> = emptyList(),
    val vibeTags: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
)

data class BlendComputation(
    val matchPercent: Int,
    val sharedArtists: List<String>,
    val seedArtists: List<String>,
    val vibeLabel: String
)

object TasteBlendEngine {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encode(signature: TasteSignature): String =
        json.encodeToString(TasteSignature.serializer(), signature)

    fun decodeOrNull(raw: String): TasteSignature? =
        raw.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString(TasteSignature.serializer(), it) }.getOrNull()
        }

    fun computeFriendBlend(mine: TasteSignature?, peer: TasteSignature?): BlendComputation? {
        if (peer == null || peer.topArtists.isEmpty()) return null
        val myClean = mine?.topArtists.orEmpty().map { it.trim() }.filter { it.isNotBlank() }
        val peerClean = peer.topArtists.map { it.trim() }.filter { it.isNotBlank() }
        if (peerClean.isEmpty()) return null

        val myNorm = myClean.associateBy { it.lowercase() }
        val peerNorm = peerClean.associateBy { it.lowercase() }
        val sharedNorm = myNorm.keys.intersect(peerNorm.keys)
        val sharedArtists = sharedNorm.mapNotNull { myNorm[it] ?: peerNorm[it] }.distinct()

        val myKeys = mine?.topTrackKeys.orEmpty().toSet()
        val peerKeys = peer.topTrackKeys.toSet()
        val sharedTrackCount = myKeys.intersect(peerKeys).size

        val myVibes = mine?.vibeTags.orEmpty().map { it.lowercase() }.toSet()
        val peerVibes = peer.vibeTags.map { it.lowercase() }.toSet()
        val sharedVibes = myVibes.intersect(peerVibes)

        val artistScore = if (myNorm.isEmpty()) {
            0.55f
        } else {
            val minSize = minOf(myNorm.size, peerNorm.size).coerceAtLeast(1)
            val overlapRatio = sharedNorm.size.toFloat() / minSize.toFloat()
            val fuzzyBoost = myNorm.keys.count { m ->
                peerNorm.keys.any { p -> m != p && (m.contains(p) || p.contains(m)) }
            } * 0.25f
            ((sharedNorm.size + fuzzyBoost) / minSize.toFloat()).coerceIn(0f, 1f)
                .coerceAtLeast(overlapRatio)
        }
        val trackScore = if (myKeys.isEmpty() || peerKeys.isEmpty()) {
            0.25f
        } else {
            (sharedTrackCount.toFloat() / minOf(myKeys.size, peerKeys.size).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
        val vibeScore = if (myVibes.isEmpty() || peerVibes.isEmpty()) {
            0.40f
        } else {
            (sharedVibes.size.toFloat() / minOf(myVibes.size, peerVibes.size).coerceAtLeast(1)).coerceIn(0f, 1f)
        }

        val blended = artistScore * 0.56f + trackScore * 0.24f + vibeScore * 0.20f
        val percent = (46 + (blended * 52f).toInt()).coerceIn(46, 98)

        val seedArtists = interleaveDistinct(
            sharedArtists,
            myClean,
            peerClean,
            limit = 6
        )
        val vibeLabel = when {
            sharedArtists.size >= 2 -> "Both love ${sharedArtists.take(2).joinToString(" & ")}"
            sharedArtists.size == 1 -> "Connected via ${sharedArtists.first()}"
            sharedVibes.isNotEmpty() -> "Shared ${sharedVibes.first()} energy"
            else -> "Balanced crossover mix"
        }

        return BlendComputation(
            matchPercent = percent,
            sharedArtists = sharedArtists,
            seedArtists = seedArtists,
            vibeLabel = vibeLabel
        )
    }

    fun computeRoomBlend(signatures: List<TasteSignature>): BlendComputation? {
        val valid = signatures.filter { it.topArtists.isNotEmpty() }
        if (valid.size < 2) {
            val single = valid.firstOrNull() ?: return null
            return BlendComputation(
                matchPercent = 82,
                sharedArtists = single.topArtists.take(2),
                seedArtists = single.topArtists.take(5),
                vibeLabel = "Seeded from room taste"
            )
        }

        var pairSum = 0
        var pairCount = 0
        for (i in 0 until valid.size) {
            for (j in i + 1 until valid.size) {
                computeFriendBlend(valid[i], valid[j])?.let {
                    pairSum += it.matchPercent
                    pairCount++
                }
            }
        }
        val avgPercent = if (pairCount > 0) (pairSum / pairCount).coerceIn(48, 98) else 74

        val artistFrequency = LinkedHashMap<String, Int>()
        val canonicalArtist = LinkedHashMap<String, String>()
        valid.forEach { sig ->
            sig.topArtists.forEach { raw ->
                val clean = raw.trim()
                val key = clean.lowercase()
                if (clean.isNotBlank()) {
                    canonicalArtist.putIfAbsent(key, clean)
                    artistFrequency[key] = (artistFrequency[key] ?: 0) + 1
                }
            }
        }
        val sharedArtists = artistFrequency.entries
            .filter { it.value >= 2 }
            .sortedByDescending { it.value }
            .mapNotNull { canonicalArtist[it.key] }

        val perMemberLists = valid.map { it.topArtists }
        val roundRobinSeeds = LinkedHashSet<String>()
        sharedArtists.take(2).forEach { roundRobinSeeds.add(it) }
        var round = 0
        while (roundRobinSeeds.size < 6 && round < 6) {
            var addedAny = false
            for (list in perMemberLists) {
                val item = list.getOrNull(round)?.trim()
                if (!item.isNullOrBlank()) {
                    val alreadyNorm = roundRobinSeeds.any { it.equals(item, ignoreCase = true) }
                    if (!alreadyNorm) roundRobinSeeds.add(item)
                    addedAny = true
                }
            }
            if (!addedAny) break
            round++
        }

        val vibeLabel = when {
            sharedArtists.isNotEmpty() -> "Everyone grooves on ${sharedArtists.take(2).joinToString(" & ")}"
            else -> "${valid.size}-listener crossover blend"
        }

        return BlendComputation(
            matchPercent = avgPercent,
            sharedArtists = sharedArtists,
            seedArtists = roundRobinSeeds.toList().take(6),
            vibeLabel = vibeLabel
        )
    }

    private fun interleaveDistinct(
        vararg lists: List<String>,
        limit: Int
    ): List<String> {
        val result = mutableListOf<String>()
        val seenNorm = HashSet<String>()
        var idx = 0
        while (result.size < limit) {
            var anyAdded = false
            for (list in lists) {
                val candidate = list.getOrNull(idx)?.trim()
                if (!candidate.isNullOrBlank()) {
                    anyAdded = true
                    if (seenNorm.add(candidate.lowercase())) {
                        result.add(candidate)
                        if (result.size >= limit) break
                    }
                }
            }
            if (!anyAdded) break
            idx++
        }
        return result
    }
}
