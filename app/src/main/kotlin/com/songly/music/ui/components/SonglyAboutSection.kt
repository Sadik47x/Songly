package com.songly.music.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.songly.music.core.ui.components.SonglyLogoBadge

/** Developer & release card shared between Settings -> About and the first-launch modal. */
@Composable
fun SonglyAboutShowcaseCard(
    versionName: String,
    modifier: Modifier = Modifier,
    showDismissButton: Boolean = false,
    onDismiss: () -> Unit = {},
    primaryActionLabel: String? = null,
    onPrimaryAction: () -> Unit = {}
) {
    val context = LocalContext.current

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Color(0xFF0C0C10),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.13f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp)
        ) {
            if (showDismissButton) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = Color.White.copy(alpha = 0.80f),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = if (showDismissButton) 42.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    SonglyLogoBadge(size = 54.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Songly",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.5).sp
                            ),
                            color = Color.White
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = Color(0xFF17171F),
                                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f))
                            ) {
                                Text(
                                    text = "v$versionName",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                            Text(
                                text = "• Android",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.45f),
                                maxLines = 1
                            )
                        }
                    }
                }

            HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.09f))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "DEVELOPER",
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 1.4.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Color.White.copy(alpha = 0.45f)
                )
                Text(
                    text = "Designed & built with care by Sadik",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.88f)
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SocialMinimalTile(
                            platform = "Instagram",
                            handle = "@sadik.yr",
                            icon = { InstagramOutlineGlyph(modifier = Modifier.size(17.dp)) },
                            onClick = { openExternalLink(context, "https://www.instagram.com/sadik.yr/") },
                            modifier = Modifier.weight(1f)
                        )
                        SocialMinimalTile(
                            platform = "X",
                            handle = "@sadik_fr",
                            icon = { XLogoGlyph(modifier = Modifier.size(15.dp)) },
                            onClick = { openExternalLink(context, "https://x.com/sadik_fr") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SocialMinimalTile(
                            platform = "GitHub",
                            handle = "Sadik47x",
                            icon = { GitHubLogoGlyph(modifier = Modifier.size(17.dp)) },
                            onClick = { openExternalLink(context, "https://github.com/Sadik47x") },
                            modifier = Modifier.weight(1f)
                        )
                        SocialMinimalTile(
                            platform = "LinkedIn",
                            handle = "sadik-mondal",
                            icon = { LinkedInLogoGlyph(modifier = Modifier.size(17.dp)) },
                            onClick = { openExternalLink(context, "https://www.linkedin.com/in/sadik-mondal") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (!primaryActionLabel.isNullOrBlank()) {
                Button(
                    onClick = onPrimaryAction,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0A0A0E)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Text(
                        text = primaryActionLabel,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            }
        }
    }
}

@Composable
fun SonglyAboutModal(
    versionName: String,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        SonglyAboutShowcaseCard(
            versionName = versionName,
            showDismissButton = true,
            onDismiss = onDismiss,
            primaryActionLabel = "Start Listening",
            onPrimaryAction = onDismiss
        )
    }
}

@Composable
private fun SocialMinimalTile(
    platform: String,
    handle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF13131A),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.11f)),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = platform,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.52f),
                    maxLines = 1
                )
                Text(
                    text = handle,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun InstagramOutlineGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokePx = size.minDimension * 0.11f
        val inset = strokePx / 2f
        val s = size.minDimension - strokePx
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(inset, inset),
            size = Size(s, s),
            cornerRadius = CornerRadius(s * 0.28f, s * 0.28f),
            style = Stroke(width = strokePx)
        )
        drawCircle(
            color = Color.White,
            radius = s * 0.24f,
            center = Offset(size.width / 2f, size.height / 2f),
            style = Stroke(width = strokePx)
        )
        drawCircle(
            color = Color.White,
            radius = s * 0.06f,
            center = Offset(size.width * 0.74f, size.height * 0.26f)
        )
    }
}

@Composable
private fun XLogoGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * 0.13f
        drawLine(
            color = Color.White,
            start = Offset(w * 0.16f, h * 0.16f),
            end = Offset(w * 0.84f, h * 0.84f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = Color.White,
            start = Offset(w * 0.84f, h * 0.16f),
            end = Offset(w * 0.16f, h * 0.84f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun GitHubLogoGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val octo = Path().apply {
            moveTo(w * 0.39f, h * 0.27f)
            quadraticTo(w * 0.50f, h * 0.24f, w * 0.61f, h * 0.27f)
            lineTo(w * 0.75f, h * 0.17f)
            quadraticTo(w * 0.79f, h * 0.28f, w * 0.76f, h * 0.41f)
            cubicTo(w * 0.84f, h * 0.52f, w * 0.80f, h * 0.68f, w * 0.62f, h * 0.71f)
            quadraticTo(w * 0.67f, h * 0.76f, w * 0.67f, h * 0.90f)
            lineTo(w * 0.33f, h * 0.90f)
            quadraticTo(w * 0.33f, h * 0.76f, w * 0.38f, h * 0.71f)
            cubicTo(w * 0.20f, h * 0.68f, w * 0.16f, h * 0.52f, w * 0.24f, h * 0.41f)
            quadraticTo(w * 0.21f, h * 0.28f, w * 0.25f, h * 0.17f)
            lineTo(w * 0.39f, h * 0.27f)
            close()
        }
        drawPath(path = octo, color = Color.White)

        val tail = Path().apply {
            moveTo(w * 0.34f, h * 0.83f)
            cubicTo(w * 0.23f, h * 0.83f, w * 0.22f, h * 0.73f, w * 0.14f, h * 0.73f)
        }
        drawPath(
            path = tail,
            color = Color.White,
            style = Stroke(width = w * 0.09f, cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun LinkedInLogoGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokePx = size.minDimension * 0.10f
        val inset = strokePx / 2f
        val s = size.minDimension - strokePx
        val w = size.width
        val h = size.height

        drawRoundRect(
            color = Color.White,
            topLeft = Offset(inset, inset),
            size = Size(s, s),
            cornerRadius = CornerRadius(s * 0.22f, s * 0.22f),
            style = Stroke(width = strokePx)
        )
        drawCircle(
            color = Color.White,
            radius = w * 0.06f,
            center = Offset(w * 0.31f, h * 0.31f)
        )
        drawLine(
            color = Color.White,
            start = Offset(w * 0.31f, h * 0.45f),
            end = Offset(w * 0.31f, h * 0.71f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )
        val nPath = Path().apply {
            moveTo(w * 0.48f, h * 0.71f)
            lineTo(w * 0.48f, h * 0.45f)
            moveTo(w * 0.48f, h * 0.52f)
            quadraticTo(w * 0.59f, h * 0.38f, w * 0.70f, h * 0.52f)
            lineTo(w * 0.70f, h * 0.71f)
        }
        drawPath(
            path = nPath,
            color = Color.White,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun openExternalLink(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
