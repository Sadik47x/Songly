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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.songly.music.core.model.ArtworkUrlUpgrader
import com.songly.music.core.model.Track
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LyricCardTheme(
    val label: String,
    val topColor: Int,
    val midColor: Int,
    val botColor: Int,
    val accentColor: Int,
    val cardColor: Int,
    val textColor: Int,
    val subTextColor: Int
) {
    OBSIDIAN(
        label = "Midnight",
        topColor = 0xFF14111D.toInt(),
        midColor = 0xFF0A0A0F.toInt(),
        botColor = 0xFF07070A.toInt(),
        accentColor = 0xFFFF4B72.toInt(),
        cardColor = 0xFF161622.toInt(),
        textColor = Color.WHITE,
        subTextColor = 0xB8FFFFFF.toInt()
    ),
    CRIMSON(
        label = "Crimson",
        topColor = 0xFF471126.toInt(),
        midColor = 0xFF280915.toInt(),
        botColor = 0xFF12050B.toInt(),
        accentColor = 0xFFFF7A9A.toInt(),
        cardColor = 0xFF310D1B.toInt(),
        textColor = Color.WHITE,
        subTextColor = 0xC8FFFFFF.toInt()
    ),
    EMERALD(
        label = "Emerald",
        topColor = 0xFF0E3026.toInt(),
        midColor = 0xFF081B16.toInt(),
        botColor = 0xFF050E0C.toInt(),
        accentColor = 0xFF34D399.toInt(),
        cardColor = 0xFF102821.toInt(),
        textColor = Color.WHITE,
        subTextColor = 0xC0FFFFFF.toInt()
    ),
    PAPER(
        label = "Minimal",
        topColor = 0xFFF7F4EF.toInt(),
        midColor = 0xFFEDE8E0.toInt(),
        botColor = 0xFFE3DDD3.toInt(),
        accentColor = 0xFFE11D48.toInt(),
        cardColor = 0xFFFFFFFF.toInt(),
        textColor = 0xFF141419.toInt(),
        subTextColor = 0xFF52525E.toInt()
    )
}

/**
 * Generates an editorial 1080x1920 Songly Lyric Story PNG card for Instagram / WhatsApp / X sharing.
 */
object LyricsShareCardRenderer {

    suspend fun renderAndGetShareUri(
        context: Context,
        track: Track,
        lines: List<String>,
        theme: LyricCardTheme
    ): Uri? = withContext(Dispatchers.IO) {
        val cleanLines = lines.map { it.trim() }.filter { it.isNotBlank() }.take(4)
        if (cleanLines.isEmpty()) return@withContext null

        runCatching {
            val coverBitmap = track.artworkUrl?.let { fetchBitmapSafe(it) }
            val poster = drawLyricsPoster(track, cleanLines, theme, coverBitmap)
            coverBitmap?.recycle()

            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val outFile = File(dir, "songly_lyrics_card.png")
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

    private fun drawLyricsPoster(
        track: Track,
        lines: List<String>,
        theme: LyricCardTheme,
        artwork: Bitmap?
    ): Bitmap {
        val w = 1080
        val h = 1920
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(theme.topColor, theme.midColor, theme.botColor),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        // Centered Quote Card Container
        val cardLeft = 92f
        val cardRight = w - 92f
        val cardTop = 270f
        val cardBottom = 1580f
        val cardWidth = (cardRight - cardLeft).toInt()
        val cardRect = RectF(cardLeft, cardTop, cardRight, cardBottom)

        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.cardColor }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = if (theme == LyricCardTheme.PAPER) 0x1A000000 else 0x24FFFFFF
        }
        canvas.drawRoundRect(cardRect, 44f, 44f, cardFill)
        canvas.drawRoundRect(cardRect, 44f, 44f, borderPaint)

        // Track Artwork + Header Row inside Card
        val artLeft = cardLeft + 62f
        val artTop = cardTop + 62f
        val artSize = 148f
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
            canvas.drawRoundRect(artRect, 24f, 24f, shaderPaint)
            if (scaled !== artwork) scaled.recycle()
        } else {
            drawEmblem(canvas, artLeft, artTop, artSize)
        }

        val textLeft = artLeft + artSize + 34f
        val textMaxW = (cardRight - 60f) - textLeft
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.textColor
            textSize = 40f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.subTextColor
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val cleanTitle = TextUtils.ellipsize(track.title, titlePaint, textMaxW, TextUtils.TruncateAt.END).toString()
        val cleanArtist = TextUtils.ellipsize(track.artist, artistPaint, textMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(cleanTitle, textLeft, artTop + 64f, titlePaint)
        canvas.drawText(cleanArtist, textLeft, artTop + 114f, artistPaint)

        // Subtle divider below header
        val divPaint = Paint().apply {
            color = if (theme == LyricCardTheme.PAPER) 0x14000000 else 0x1AFFFFFF
            strokeWidth = 2f
        }
        canvas.drawLine(artLeft, artTop + artSize + 44f, cardRight - 62f, artTop + artSize + 44f, divPaint)

        // Quote Mark Accent
        val quotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.accentColor
            textSize = 84f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("“", artLeft, artTop + artSize + 132f, quotePaint)

        // Lyric Lines Multi-line Auto-Fit Layout (prevents any overlap over footer watermark)
        val availTop = artTop + artSize + 160f
        val availBottom = cardBottom - 166f
        val maxAvailHeight = (availBottom - availTop).toInt().coerceAtLeast(180)
        val lyricLayoutWidth = (cardWidth - 124).coerceAtLeast(300)

        val candidates = listOf(
            Triple("\n\n", 60f, 1.15f),
            Triple("\n\n", 52f, 1.13f),
            Triple("\n\n", 45f, 1.11f),
            Triple("\n", 44f, 1.15f),
            Triple("\n", 38f, 1.12f),
            Triple("\n", 34f, 1.10f)
        )
        var chosenLayout: StaticLayout? = null
        for ((sep, sizePx, mult) in candidates) {
            val textCandidate = lines.joinToString(sep)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.textColor
                textSize = sizePx
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val built = StaticLayout.Builder
                .obtain(textCandidate, 0, textCandidate.length, paint, lyricLayoutWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(8f, mult)
                .setMaxLines(14)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            chosenLayout = built
            if (built.height <= maxAvailHeight) break
        }
        val layout = chosenLayout!!
        val verticalOffset = availTop + ((maxAvailHeight - layout.height).coerceAtLeast(0) / 2f)
        canvas.save()
        canvas.clipRect(artLeft - 4f, availTop, cardRight - 58f, availBottom)
        canvas.translate(artLeft, verticalOffset)
        layout.draw(canvas)
        canvas.restore()

        // Bottom Brand Row inside Card
        drawEmblem(canvas, artLeft, cardBottom - 116f, 58f)
        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.textColor
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subBrandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.subTextColor
            textSize = 24f
        }
        canvas.drawText("Songly", artLeft + 76f, cardBottom - 84f, brandPaint)
        canvas.drawText("Lyrics Card", cardRight - 196f, cardBottom - 84f, subBrandPaint)

        return bmp
    }

    private fun drawEmblem(canvas: Canvas, left: Float, top: Float, size: Float) {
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
