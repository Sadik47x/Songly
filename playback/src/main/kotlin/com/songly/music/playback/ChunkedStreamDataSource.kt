package com.songly.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Fetches googlevideo streams (detected by `clen` query parameter) in bounded [chunkBytes]
 * `Range` requests instead of one unbounded GET. This avoids HTTP 403 rejections on range-less
 * opens and defeats server-side per-connection bandwidth throttling (~15 KB/s -> line rate).
 * Non-googlevideo URLs pass straight through untouched.
 */
@OptIn(UnstableApi::class)
class ChunkedStreamDataSource(
    private val upstream: DataSource,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES
) : DataSource {

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val chunkBytes: Long = DEFAULT_CHUNK_BYTES
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedStreamDataSource(upstreamFactory.createDataSource(), chunkBytes)
    }

    private var baseSpec: DataSpec? = null
    private var position = 0L
    private var bytesRemaining = 0L
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var passthrough = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position

        val total = extractClen(dataSpec.uri.toString())
        if (total == null || total <= 0L) {
            passthrough = true
            chunkOpen = true
            return upstream.open(dataSpec)
        }

        passthrough = false
        bytesRemaining = computeRemainingBytes(total, position, dataSpec.length)
        chunkRemaining = 0L
        chunkOpen = false
        if (bytesRemaining > 0L) {
            openNextChunk()
        }
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (passthrough) {
            return upstream.read(buffer, offset, length)
        }
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        var emptyReads = 0
        while (true) {
            if (!chunkOpen || chunkRemaining == 0L) {
                closeCurrentChunk()
                if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
                openNextChunk()
            }

            val toRead = minOf(length.toLong(), chunkRemaining).toInt()
            val read = upstream.read(buffer, offset, toRead)
            if (read == C.RESULT_END_OF_INPUT) {
                closeCurrentChunk()
                if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
                emptyReads += 1
                if (emptyReads >= MAX_EMPTY_RANGES) {
                    throw IOException("Stream truncated early with $bytesRemaining bytes remaining")
                }
                continue
            }
            emptyReads = 0
            position += read
            bytesRemaining -= read
            chunkRemaining -= read
            return read
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
        closeCurrentChunk()
    }

    private fun openNextChunk() {
        val specBase = baseSpec ?: throw IOException("Missing base DataSpec")
        val length = minOf(chunkBytes, bytesRemaining)
        val chunkSpec = specBase.buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        val opened = upstream.open(chunkSpec)
        chunkOpen = true
        chunkRemaining = if (opened == C.LENGTH_UNSET.toLong()) length else opened
    }

    private fun closeCurrentChunk() {
        if (chunkOpen) {
            chunkOpen = false
            chunkRemaining = 0L
            runCatching { upstream.close() }
        }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 512L * 1024L
        private const val MAX_EMPTY_RANGES = 8
        private val CLEN_REGEX = Regex("[?&]clen=(\\d+)")

        internal fun extractClen(url: String): Long? =
            CLEN_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()

        internal fun computeRemainingBytes(
            totalBytes: Long,
            position: Long,
            requestedLength: Long
        ): Long {
            val end = if (requestedLength == C.LENGTH_UNSET.toLong()) {
                totalBytes
            } else {
                minOf(totalBytes, position + requestedLength)
            }
            return (end - position).coerceAtLeast(0L)
        }

        internal fun planChunkOffsets(
            totalBytes: Long,
            startPosition: Long,
            requestedLength: Long,
            chunkBytes: Long
        ): List<Pair<Long, Long>> {
            var remaining = computeRemainingBytes(totalBytes, startPosition, requestedLength)
            var pos = startPosition
            val chunks = mutableListOf<Pair<Long, Long>>()
            while (remaining > 0L) {
                val len = minOf(chunkBytes, remaining)
                chunks += pos to len
                pos += len
                remaining -= len
            }
            return chunks
        }
    }
}
