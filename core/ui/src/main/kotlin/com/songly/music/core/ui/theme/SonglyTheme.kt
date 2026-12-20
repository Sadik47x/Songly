package com.songly.music.core.ui.theme

import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.songly.music.core.model.ArtworkUrlUpgrader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object SonglyPaletteDefaults {
    val AccentRose = Color(0xFFFF3B5C)
    val AccentViolet = Color(0xFF8B5CF6)
    val MidnightSurface = Color(0xFF0A0A0F)
    val MidnightCard = Color(0xFF151520)
    val PureBlack = Color(0xFF000000)
}

val SonglyShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

val SonglyTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun rememberArtworkAccentColor(
    artworkUrl: String?,
    enabled: Boolean,
    fallback: Color = SonglyPaletteDefaults.AccentRose
): Color {
    val context = LocalContext.current
    var extracted by remember(artworkUrl, enabled) { mutableStateOf(fallback) }

    LaunchedEffect(artworkUrl, enabled) {
        if (!enabled || artworkUrl.isNullOrBlank()) {
            extracted = fallback
            return@LaunchedEffect
        }
        val color = withContext(Dispatchers.IO) {
            runCatching {
                val loader = SingletonImageLoader.get(context)
                val upgradedUrl = ArtworkUrlUpgrader.upgrade(artworkUrl, 600) ?: artworkUrl
                val req = ImageRequest.Builder(context)
                    .data(upgradedUrl)
                    .allowHardware(false)
                    .size(128)
                    .build()
                val res = loader.execute(req)
                if (res is SuccessResult) {
                    val bmp = res.image.toBitmap()
                    val palette = Palette.from(bmp).generate()
                    val rgb = palette.getVibrantColor(
                        palette.getLightVibrantColor(
                            palette.getMutedColor(0)
                        )
                    )
                    if (rgb != 0) Color(rgb) else fallback
                } else {
                    fallback
                }
            }.getOrDefault(fallback)
        }
        extracted = color
    }

    val animated by animateColorAsState(
        targetValue = extracted,
        animationSpec = tween(durationMillis = 500),
        label = "artwork_accent"
    )
    return animated
}

@Composable
fun SonglyTheme(
    pureBlack: Boolean = false,
    accentColor: Color = SonglyPaletteDefaults.AccentRose,
    content: @Composable () -> Unit
) {
    val background = if (pureBlack) SonglyPaletteDefaults.PureBlack else SonglyPaletteDefaults.MidnightSurface
    val surfaceContainer = if (pureBlack) Color(0xFF101016) else SonglyPaletteDefaults.MidnightCard
    val surfaceElevated = if (pureBlack) Color(0xFF171720) else Color(0xFF1D1D2B)
    val onDark = Color(0xFFF6F6FA)
    val mutedOnDark = Color(0xFFB4B6C8)

    // Darken pastel album accents so foreground icons keep readable contrast
    val accessiblePrimary = if (accentColor.luminance() > 0.62f) {
        accentColor.copy(
            red = accentColor.red * 0.72f,
            green = accentColor.green * 0.72f,
            blue = accentColor.blue * 0.72f
        )
    } else {
        accentColor
    }
    val onPrimaryColor = if (accessiblePrimary.luminance() > 0.45f) Color(0xFF0A0A0F) else Color.White

    val scheme = darkColorScheme(
        primary = accessiblePrimary,
        onPrimary = onPrimaryColor,
        primaryContainer = accessiblePrimary.copy(alpha = 0.24f),
        onPrimaryContainer = onDark,
        secondary = SonglyPaletteDefaults.AccentViolet,
        onSecondary = Color.White,
        secondaryContainer = accessiblePrimary.copy(alpha = 0.22f),
        onSecondaryContainer = onDark,
        tertiary = Color(0xFF22D3EE),
        onTertiary = Color(0xFF061318),
        background = background,
        onBackground = onDark,
        surface = background,
        onSurface = onDark,
        surfaceVariant = surfaceContainer,
        onSurfaceVariant = mutedOnDark,
        surfaceContainerLowest = background,
        surfaceContainerLow = surfaceContainer,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = Color(0xFF252536),
        outline = Color.White.copy(alpha = 0.16f),
        outlineVariant = Color.White.copy(alpha = 0.10f)
    )

    MaterialTheme(
        colorScheme = scheme,
        typography = SonglyTypography,
        shapes = SonglyShapes
    ) {
        CompositionLocalProvider(LocalContentColor provides onDark) {
            content()
        }
    }
}
