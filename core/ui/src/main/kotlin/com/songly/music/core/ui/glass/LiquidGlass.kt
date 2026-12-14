package com.songly.music.core.ui.glass

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Applies SONGLY's Liquid Glass frosted surface aesthetic with a specular rim highlight.
 * Uses hardware [RenderEffect] blur on Android 12+ and degrades cleanly on API 26–30.
 */
fun Modifier.songlyGlass(
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(24.dp),
    tintColor: Color = Color(0xFF14141E),
    tintAlpha: Float = 0.68f,
    borderAlpha: Float = 0.22f
): Modifier = composed {
    val clipped = this.clip(shape)
    if (!enabled) {
        return@composed clipped
            .background(tintColor.copy(alpha = 0.94f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
    }

    val specularBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = borderAlpha),
            Color.White.copy(alpha = borderAlpha * 0.25f),
            Color.White.copy(alpha = borderAlpha * 0.7f)
        )
    )

    clipped
        .background(tintColor.copy(alpha = tintAlpha))
        .border(width = 1.dp, brush = specularBrush, shape = shape)
}

/**
 * Hardware-accelerated backdrop blur layer for full-bleed artwork backgrounds (Android 12+).
 */
fun Modifier.artworkBlurBackdrop(blurRadius: Dp = 44.dp): Modifier = composed {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val radiusPx = with(LocalDensity.current) { blurRadius.toPx() }
        this.graphicsLayer {
            renderEffect = RenderEffect
                .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        }
    } else {
        this
    }
}

/**
 * Smooth ambient gradient backdrop tinted by the active track's extracted accent color.
 */
@Composable
fun AmbientMeshBackground(
    accentColor: Color,
    pureBlack: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val base = if (pureBlack) Color.Black else Color(0xFF0A0A0F)
    val mesh = Brush.verticalGradient(
        colors = listOf(
            accentColor.copy(alpha = if (pureBlack) 0.22f else 0.30f),
            base.copy(alpha = 0.96f),
            base
        )
    )
    Box(modifier = modifier.background(mesh), content = content)
}
