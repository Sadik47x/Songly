package com.songly.music.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.songly.music.core.model.ArtworkUrlUpgrader
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Generates an editorial 1080x1920 Songly-branded Listening Stats PNG share card
 * (Spotify Wrapped Story format) for Instagram / WhatsApp / X sharing.
 */
object WrappedShareCardRenderer {

    suspend fun renderAndGetShareUri(
        context: Context,
        summary: TasteProfileSummary
    ): Uri? = withContext(Dispatchers.IO) {
        runCatching {
            val coverUrl = summary.topTracks.firstOrNull()?.track?.artworkUrl
            val coverBitmap = coverUrl?.let { fetchBitmapSafe(it) }
            val poster = drawPosterBitmap(summary, coverBitmap)
            coverBitmap?.recycle()

            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val outFile = File(dir, "songly_stats_card.png")
            FileOutputStream(outFile).use { fos ->
                poster.compress(Bitmap.CompressFormat.PNG, 96, fos)
            }
            poster.recycle()

            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        }.getOrNull()
    }

    private fun fetchBitmapSafe(rawUrl: String): Bitmap? {
        for (candidate in ArtworkUrlUpgrader.candidateUrls(rawUrl)) {
            val bmp = runCatching {
                val conn = (URL(candidate).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4_000
                    readTimeout = 5_000
                    instanceFollowRedirects = true
                }
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { stream -> BitmapFactory.decodeStream(stream) }
                } else {
                    null
                }
            }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }

    private fun drawPosterBitmap(summary: TasteProfileSummary, artwork: Bitmap?): Bitmap {
        val w = 1080
        val h = 1920
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Clean matte obsidian background + top subtle ambient accent band
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(0xFF14111D.toInt(), 0xFF0A0A0F.toInt(), 0xFF07070A.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Editorial thin outer border frame
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = 0x22FFFFFF
        }
        canvas.drawRoundRect(RectF(42f, 42f, w - 42f, h - 42f), 44f, 44f, framePaint)

        // Header: Songly Logo Crest + Brand Name + Year
        drawSonglyEmblem(canvas, left = 84f, top = 88f, size = 86f)
        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("Songly", 190f, 134f, brandPaint)

        val yearLabel = "LISTENING STATS • ${Calendar.getInstance().get(Calendar.YEAR)}"
        val tagPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFF4B72.toInt()
            textSize = 24f
            letterSpacing = 0.12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(yearLabel, 190f, 168f, tagPaint)

        // Center Cover Art Block (#1 Song artwork or brand showcase)
        val artTop = 228f
        val artSize = 430f
        val artLeft = (w - artSize) / 2f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
        if (artwork != null) {
            val scaled = Bitmap.createScaledBitmap(artwork, artSize.toInt(), artSize.toInt(), true)
            val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { s ->
                    val m = android.graphics.Matrix()
                    m.setTranslate(artLeft, artTop)
                    s.setLocalMatrix(m)
                }
            }
            canvas.drawRoundRect(artRect, 42f, 42f, shaderPaint)
            if (scaled !== artwork) scaled.recycle()
        } else {
            val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A1A26.toInt() }
            canvas.drawRoundRect(artRect, 42f, 42f, placeholderPaint)
            drawSonglyEmblem(canvas, artLeft + 115f, artTop + 115f, 200f)
        }
        canvas.drawRoundRect(artRect, 42f, 42f, framePaint)

        // Primary Stat Hero Row
        val heroDurationText = if (summary.totalMinutesListened == 0L && summary.totalListenedSeconds > 0L) {
            "${summary.totalListenedSeconds} sec"
        } else {
            "${summary.totalMinutesListened} min"
        }
        val minutesVal = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 112f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(heroDurationText, w / 2f, 775f, minutesVal)

        val subMetaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB8FFFFFF.toInt()
            textSize = 30f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "${summary.totalPlays} plays  •  ${summary.uniqueTracksCount} songs  •  ${summary.personaTitle}",
            w / 2f,
            822f,
            subMetaPaint
        )

        // Editorial Two-Column Card Area (Top Artists & Top Tracks)
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF14141E.toInt() }
        val cardRect = RectF(80f, 874f, w - 80f, 1690f)
        canvas.drawRoundRect(cardRect, 36f, 36f, cardFill)
        canvas.drawRoundRect(cardRect, 36f, 36f, framePaint)

        val sectionHdr = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFA855F7.toInt()
            textSize = 26f
            letterSpacing = 0.14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemBold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val itemSub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            textSize = 25f
        }
        val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFF4B72.toInt()
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        // Top Songs Section (Top 5)
        canvas.drawText("TOP SONGS", 124f, 940f, sectionHdr)
        var y = 995f
        val topTracks = summary.topTracks.take(5)
        if (topTracks.isEmpty()) {
            canvas.drawText("Keep listening to fill your Top 5!", 124f, y, itemSub)
        } else {
            topTracks.forEachIndexed { idx, stat ->
                canvas.drawText("0${idx + 1}", 124f, y, rankPaint)
                val title = TextUtils.ellipsize(stat.track.title, itemBold, 740f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(title, 192f, y, itemBold)
                val artistLine = TextUtils.ellipsize(
                    "${stat.track.artist} • ${stat.playCount} plays",
                    itemSub,
                    740f,
                    TextUtils.TruncateAt.END
                ).toString()
                canvas.drawText(artistLine, 192f, y + 34f, itemSub)
                y += 88f
            }
        }

        // Divider line
        val divPaint = Paint().apply {
            color = 0x1EFFFFFF
            strokeWidth = 2f
        }
        canvas.drawLine(124f, 1445f, w - 124f, 1445f, divPaint)

        // Top Artists Row (Top 3)
        canvas.drawText("TOP ARTISTS", 124f, 1498f, sectionHdr)
        val topArtists = summary.topArtists.take(3)
        var ay = 1554f
        if (topArtists.isEmpty()) {
            canvas.drawText("Your favorite artists will appear here.", 124f, ay, itemSub)
        } else {
            topArtists.forEachIndexed { idx, art ->
                canvas.drawText("0${idx + 1}", 124f, ay, rankPaint)
                val name = TextUtils.ellipsize("${art.artist}  (${art.totalMinutes} min)", itemBold, 740f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(name, 192f, ay, itemBold)
                ay += 48f
            }
        }

        // Subtle Centered Brand Signature (no social handles)
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            textSize = 24f
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        canvas.drawText("Songly by Sadik", w / 2f, 1806f, footerPaint)

        return bmp
    }

    private fun drawSonglyEmblem(canvas: Canvas, left: Float, top: Float, size: Float) {
        val rect = RectF(left, top, left + size, top + size)
        val corner = size * 0.28f
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(left, top, left + size, top + size, 0xFF0E0B1A.toInt(), 0xFF2B0B21.toInt(), Shader.TileMode.CLAMP)
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = size * 0.045f
            shader = LinearGradient(left, top, left + size, top + size, intArrayOf(0xFFFF4B72.toInt(), 0xFFA855F7.toInt(), 0xFF22D3EE.toInt()), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(rect, corner, corner, bg)
        canvas.drawRoundRect(rect, corner, corner, stroke)

        val tops = floatArrayOf(0.38f, 0.24f, 0.19f, 0.39f, 0.47f)
        val bots = floatArrayOf(0.57f, 0.65f, 0.81f, 0.76f, 0.67f)
        val xs = floatArrayOf(0.26f, 0.38f, 0.50f, 0.62f, 0.74f)
        val bw = size * 0.088f
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0..4) {
            val ty = top + size * tops[i]
            val by = top + size * bots[i]
            val lx = left + size * xs[i] - bw / 2f
            barPaint.shader = LinearGradient(lx, ty, lx + bw, by, 0xFFFF5C80.toInt(), 0xFF22D3EE.toInt(), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(RectF(lx, ty, lx + bw, by), bw / 2f, bw / 2f, barPaint)
        }
    }
}
