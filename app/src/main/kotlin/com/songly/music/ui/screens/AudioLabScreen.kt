package com.songly.music.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songly.music.core.database.SonglySettings
import com.songly.music.core.model.CrossmixMode
import com.songly.music.core.model.DspSettingsSnapshot
import com.songly.music.core.model.EqPreset
import com.songly.music.core.ui.glass.songlyGlass
import com.songly.music.playback.CrossmixTelemetry
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioLabScreen(
    dspState: DspSettingsSnapshot,
    settings: SonglySettings,
    audioLevelRms: Float,
    crossmixTelemetry: CrossmixTelemetry,
    onBack: () -> Unit,
    onEqEnabledChange: (Boolean) -> Unit,
    onPresetSelect: (EqPreset) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onPreampChange: (Float) -> Unit,
    onBassBoostChange: (Float) -> Unit,
    onSpatialWidthChange: (Float) -> Unit,
    onLoudnessChange: (Boolean) -> Unit,
    onSkipSilenceChange: (Boolean) -> Unit,
    onSlowedReverbChange: (Boolean) -> Unit,
    onEightDChange: (Boolean) -> Unit,
    onKaraokeModeChange: (Boolean) -> Unit,
    onBeatGlowChange: (Boolean) -> Unit,
    onCrossmixModeChange: (CrossmixMode) -> Unit,
    onCrossfadeSecondsChange: (Float) -> Unit,
    onResetDsp: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Text("Pro Audio Lab", style = MaterialTheme.typography.headlineMedium)
                }
                TextButton(onClick = onResetDsp) {
                    Text("Reset Flat")
                }
            }
        }

        // Live Signal Chain & Dual-Deck Crossmix Telemetry
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${crossmixTelemetry.activeDeckLabel} • Direct PCM DSP",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Surface(
                        color = when {
                            crossmixTelemetry.isCrossfading -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                            crossmixTelemetry.isStandbyArmed -> Color(0xFF10B981).copy(alpha = 0.22f)
                            else -> Color.White.copy(alpha = 0.10f)
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        val badgeLabel = when {
                            crossmixTelemetry.isCrossfading ->
                                "Mixing ${(crossmixTelemetry.crossfadeProgress * 100).roundToInt()}%"
                            crossmixTelemetry.isStandbyArmed -> "Next Armed"
                            settings.crossmixMode == CrossmixMode.OFF || settings.crossfadeSeconds < 0.5f ->
                                "Crossmix Off"
                            else -> "Standby Ready"
                        }
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = when {
                                crossmixTelemetry.isCrossfading -> MaterialTheme.colorScheme.primary
                                crossmixTelemetry.isStandbyArmed -> Color(0xFF10B981)
                                else -> Color.White.copy(alpha = 0.78f)
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                LinearProgressIndicator(
                    progress = { audioLevelRms.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )
            }
        }

        // 10-Band Biquad Equalizer Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "10-Band Studio Equalizer",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (dspState.eqEnabled) "Biquad Double-Precision Active" else "Bypassed (Tap preset or slider to enable)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = dspState.eqEnabled, onCheckedChange = onEqEnabledChange)
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(EqPreset.entries) { preset ->
                        FilterChip(
                            selected = dspState.presetName == preset.name,
                            onClick = { onPresetSelect(preset) },
                            label = { Text(preset.label) }
                        )
                    }
                }

                EqResponseCurveCanvas(
                    gainsDb = dspState.bandGainsDb,
                    enabled = dspState.eqEnabled,
                    accentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val labels = DspSettingsSnapshot.EQ_LABELS
                    for (bandIdx in 0 until 10) {
                        val gain = dspState.bandGainsDb.getOrElse(bandIdx) { 0f }
                        EqBandColumn(
                            freqLabel = labels[bandIdx],
                            gainDb = gain,
                            enabled = dspState.eqEnabled,
                            accentColor = MaterialTheme.colorScheme.primary,
                            onGainChange = { newGain -> onBandGainChange(bandIdx, newGain) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Smart DJ Crossmix Deck Console
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Smart DJ & Dual-Deck Crossmix",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Overlap Window: ${settings.crossfadeSeconds.roundToInt()}s (Pre-arms next track cleanly on Deck B)",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = settings.crossfadeSeconds,
                    onValueChange = onCrossfadeSecondsChange,
                    valueRange = 0f..12f
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CrossmixMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.crossmixMode == mode,
                            onClick = { onCrossmixModeChange(mode) },
                            label = { Text(mode.title) }
                        )
                    }
                }
                Text(
                    text = settings.crossmixMode.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Acoustic Enhancements & Spatializer
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Acoustic Enhancements & Soundstage",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                Text(
                    text = "Preamp Gain: ${if (dspState.preampDb >= 0) "+" else ""}${"%.1f".format(dspState.preampDb)} dB",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    value = dspState.preampDb,
                    onValueChange = onPreampChange,
                    valueRange = -6f..6f
                )

                Text(
                    text = "Sub-Bass Shelf Boost: ${(dspState.bassBoostStrength * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    value = dspState.bassBoostStrength,
                    onValueChange = onBassBoostChange,
                    valueRange = 0f..1f
                )

                val widthPct = (dspState.spatialWidth * 100).roundToInt()
                Text(
                    text = "Studio Spatializer Width: $widthPct%",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    value = dspState.spatialWidth,
                    onValueChange = onSpatialWidthChange,
                    valueRange = 0.5f..1.6f
                )

                LabToggleRow(
                    title = "Smart Loudness Normalizer",
                    subtitle = "Evens out volume differences across Mars, Jupiter & Earth tracks",
                    checked = dspState.loudnessNormalize,
                    onCheckedChange = onLoudnessChange
                )

                LabToggleRow(
                    title = "Skip Dead Silence",
                    subtitle = "Tightens long silent intros and tails (>350ms below -47 dBFS)",
                    checked = dspState.skipSilence,
                    onCheckedChange = onSkipSilenceChange
                )
            }
        }

        // Real-Time Vibe & Studio Effects
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .songlyGlass(enabled = settings.liquidGlassEnabled, shape = RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Vibe & Studio Effects",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                LabToggleRow(
                    title = "Slowed + Reverb",
                    subtitle = "Warm 0.85x tempo & pitch drop with silky hall decay",
                    checked = dspState.slowedReverbEnabled,
                    onCheckedChange = onSlowedReverbChange
                )

                LabToggleRow(
                    title = "8D Spatial Orbit",
                    subtitle = "Gentle binaural rotation around your headphones + ambient air",
                    checked = dspState.eightDEnabled,
                    onCheckedChange = onEightDChange
                )

                LabToggleRow(
                    title = "Karaoke Vocal Cut",
                    subtitle = "Ducks center lead vocals for sing-along while preserving bass",
                    checked = dspState.karaokeModeEnabled,
                    onCheckedChange = onKaraokeModeChange
                )

                LabToggleRow(
                    title = "Beat-Reactive Player Glow",
                    subtitle = "Sub-bass reactive accent pulse behind album art while player is open",
                    checked = dspState.beatGlowEnabled,
                    onCheckedChange = onBeatGlowChange
                )
            }
        }
    }
}

@Composable
private fun EqResponseCurveCanvas(
    gainsDb: List<Float>,
    enabled: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.28f))
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        val midY = size.height / 2f
        // Zero dB baseline
        drawLine(
            color = Color.White.copy(alpha = 0.16f),
            start = Offset(0f, midY),
            end = Offset(size.width, midY),
            strokeWidth = 1.dp.toPx()
        )

        val count = gainsDb.size.coerceAtLeast(2)
        val stepX = size.width / (count - 1).toFloat()
        val points = (0 until count).map { i ->
            val g = if (enabled) gainsDb[i].coerceIn(-12f, 12f) else 0f
            val y = midY - (g / 12f) * (size.height * 0.44f)
            Offset(i * stepX, y)
        }

        val strokePath = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (i in 1 until points.size) {
                val prev = points[i - 1]
                val curr = points[i]
                val cx = (prev.x + curr.x) / 2f
                cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
            }
        }

        val fillPath = Path().apply {
            addPath(strokePath)
            lineTo(points.last().x, midY)
            lineTo(points.first().x, midY)
            close()
        }

        val lineColor = if (enabled) accentColor else Color.White.copy(alpha = 0.35f)
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.35f), Color.Transparent)
            )
        )
        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun EqBandColumn(
    freqLabel: String,
    gainDb: Float,
    enabled: Boolean,
    accentColor: Color,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnGainChange by rememberUpdatedState(onGainChange)
    val clamped = gainDb.coerceIn(-12f, 12f)
    val normalized = ((clamped + 12f) / 24f).coerceIn(0f, 1f)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = if (clamped > 0.05f) "+${clamped.roundToInt()}" else "${clamped.roundToInt()}",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.45f),
            textAlign = TextAlign.Center,
            maxLines = 1
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val frac = 1f - (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                        latestOnGainChange((frac * 24f - 12f).coerceIn(-12f, 12f))
                    }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val frac = 1f - (change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                        latestOnGainChange((frac * 24f - 12f).coerceIn(-12f, 12f))
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackW = 4.dp.toPx()
                val centerX = size.width / 2f
                val topPad = 8.dp.toPx()
                val usableH = (size.height - topPad * 2f).coerceAtLeast(1f)
                val zeroY = topPad + usableH / 2f
                val thumbY = topPad + (1f - normalized) * usableH

                drawRoundRect(
                    color = Color.White.copy(alpha = 0.14f),
                    topLeft = Offset(centerX - trackW / 2f, topPad),
                    size = Size(trackW, usableH),
                    cornerRadius = CornerRadius(trackW / 2f, trackW / 2f)
                )

                val fillColor = if (enabled) accentColor else Color.White.copy(alpha = 0.4f)
                val fillTop = minOf(zeroY, thumbY)
                val fillH = kotlin.math.abs(zeroY - thumbY)
                if (fillH > 0.5f) {
                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(centerX - trackW / 2f, fillTop),
                        size = Size(trackW, fillH),
                        cornerRadius = CornerRadius(trackW / 2f, trackW / 2f)
                    )
                }

                drawCircle(
                    color = Color.White,
                    radius = 6.dp.toPx(),
                    center = Offset(centerX, thumbY)
                )
            }
        }

        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = Color.White.copy(alpha = 0.72f),
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun LabToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
