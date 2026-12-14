package com.songly.music.source.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.songly.music.core.model.AudioSourceType
import com.songly.music.core.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Scans on-device audio files via Android [MediaStore.Audio.Media].
 */
@Singleton
class LocalMediaScanner @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun hasReadAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    suspend fun scanAllTracks(minDurationMs: Long = 10_000L): List<Track> =
        withContext(Dispatchers.IO) {
            if (!hasReadAudioPermission()) {
                Timber.d("Local audio permission not granted; skipping MediaStore scan")
                return@withContext emptyList()
            }

            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.MIME_TYPE
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
            val selectionArgs = arrayOf(minDurationMs.toString())
            val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

            val tracks = mutableListOf<Track>()
            runCatching {
                context.contentResolver.query(
                    collection,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        val albumId = cursor.getLong(albumIdCol)
                        val artworkUri = if (albumId > 0L) {
                            ContentUris.withAppendedId(
                                Uri.parse("content://media/external/audio/albumart"),
                                albumId
                            ).toString()
                        } else {
                            null
                        }

                        val rawTitle = cursor.getString(titleCol).orEmpty().ifBlank { "Unknown Track" }
                        val rawArtist = cursor.getString(artistCol).orEmpty()
                            .let { if (it == "<unknown>" || it.isBlank()) "Unknown Artist" else it }

                        tracks += Track(
                            id = "local_$id",
                            title = rawTitle,
                            artist = rawArtist,
                            album = cursor.getString(albumCol).orEmpty(),
                            durationMs = cursor.getLong(durationCol),
                            artworkUrl = artworkUri,
                            sourceType = AudioSourceType.LOCAL,
                            sourceUri = contentUri.toString(),
                            albumId = albumId.takeIf { it > 0L }?.toString(),
                            mimeType = cursor.getString(mimeCol)
                        )
                    }
                }
            }.onFailure {
                Timber.e(it, "Failed scanning MediaStore audio")
            }
            tracks
        }
}
