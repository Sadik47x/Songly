package com.songly.music.integrations

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/**
 * Renders a 512x512 Songly neon crest PNG so users can upload it directly to their
 * Discord Developer Application (`songly_logo` asset / app icon).
 */
object DiscordLogoExporter {

    fun exportLogoPng(context: Context): Result<String> = runCatching {
        val size = 512
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val center = size / 2f
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                center,
                center * 0.85f,
                center * 1.15f,
                intArrayOf(
                    Color.parseColor("#1B1440"),
                    Color.parseColor("#0D1020"),
                    Color.parseColor("#06070F")
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Outer neon gradient halo ring
        val ringRect = RectF(46f, 46f, size - 46f, size - 46f)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 18f
            shader = LinearGradient(
                46f,
                46f,
                size - 46f,
                size - 46f,
                intArrayOf(
                    Color.parseColor("#22D3EE"),
                    Color.parseColor("#6366F1"),
                    Color.parseColor("#EC4899")
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawOval(ringRect, ringPaint)

        // Soft inner ambient glow
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                center,
                center,
                165f,
                intArrayOf(
                    Color.argb(95, 34, 211, 238),
                    Color.argb(42, 139, 92, 246),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(center, center, 165f, glowPaint)

        // Stylized 5-bar Songly wave crest forming an ascending sonic silhouette
        val barHeights = floatArrayOf(92f, 174f, 236f, 152f, 108f)
        val barWidth = 30f
        val gap = 22f
        val totalWidth = barHeights.size * barWidth + (barHeights.size - 1) * gap
        val startX = center - totalWidth / 2f
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                startX,
                120f,
                startX + totalWidth,
                size - 120f,
                intArrayOf(
                    Color.parseColor("#38BDF8"),
                    Color.parseColor("#A78BFA"),
                    Color.parseColor("#F472B6")
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        barHeights.forEachIndexed { idx, h ->
            val left = startX + idx * (barWidth + gap)
            val top = center - h / 2f
            canvas.drawRoundRect(
                RectF(left, top, left + barWidth, top + h),
                barWidth / 2f,
                barWidth / 2f,
                barPaint
            )
        }

        val fileName = "songly_discord_logo.png"
        val savedLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Songly")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create MediaStore logo entry")
            resolver.openOutputStream(uri)?.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG encode failed" }
            } ?: error("Could not open output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Pictures/Songly/$fileName"
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                "Songly"
            ).apply { mkdirs() }
            val outFile = File(dir, fileName)
            FileOutputStream(outFile).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG encode failed" }
            }
            outFile.absolutePath
        }
        bitmap.recycle()
        savedLocation
    }
}
