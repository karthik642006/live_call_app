package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.segmentation.CustomBackgroundPreset
import com.example.core.segmentation.SegmentationMetrics
import com.example.core.segmentation.SegmentationRenderMode
import com.example.core.segmentation.SegmentationStatus
import com.example.ui.components.VideoSurface
import com.example.ui.theme.HoloAmber
import com.example.ui.theme.HoloEmerald
import com.example.ui.theme.HoloGlassSurface
import com.example.ui.theme.HoloRose
import com.example.ui.theme.MonoFontFamily
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import java.util.Locale

@Composable
fun SegmentationPreviewScreen(
    localVideoTrack: VideoTrack?,
    previewBitmap: Bitmap?,
    eglBaseContext: EglBase.Context,
    isFrontCamera: Boolean,
    mode: SegmentationRenderMode,
    backgroundPreset: CustomBackgroundPreset,
    metrics: SegmentationMetrics,
    errorMessage: String?,
    onSelectMode: (SegmentationRenderMode) -> Unit,
    onSelectPreset: (CustomBackgroundPreset) -> Unit,
    onSwitchCamera: () -> Unit,
    onReturnNormal: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Full-bleed live verification surface
        when {
            errorMessage != null -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            mode == SegmentationRenderMode.ORIGINAL -> {
                if (localVideoTrack != null) {
                    VideoSurface(
                        videoTrack = localVideoTrack,
                        eglBaseContext = eglBaseContext,
                        mirror = isFrontCamera,
                        isOverlay = false,
                        contentDescriptionText = stringResource(R.string.cd_local_video),
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            else -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (mode == SegmentationRenderMode.BACKGROUND_REMOVED) {
                        TransparencyCheckerboard(modifier = Modifier.fillMaxSize())
                    }
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.cd_segmentation_preview),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = if (isFrontCamera) -1f else 1f
                                }
                        )
                    } else if (localVideoTrack != null) {
                        VideoSurface(
                            videoTrack = localVideoTrack,
                            eglBaseContext = eglBaseContext,
                            mirror = isFrontCamera,
                            isOverlay = false,
                            contentDescriptionText = stringResource(R.string.cd_local_video),
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // Top navigation & segmentation status bar
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = HoloGlassSurface,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .testTag("segmentation_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back)
                )
            }

            SegmentationStatusPill(metrics = metrics)

            IconButton(
                onClick = onSwitchCamera,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = HoloGlassSurface,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .testTag("segmentation_switch_camera_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cameraswitch,
                    contentDescription = stringResource(R.string.cd_switch_camera)
                )
            }
        }

        // Bottom control & live performance telemetry deck
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(HoloGlassSurface)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(24.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Quick background removal toggle + model badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.segmentation_toggle_bg_removal),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${metrics.modelName} • ${metrics.modelLicense}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = mode != SegmentationRenderMode.ORIGINAL,
                    onCheckedChange = { enabled ->
                        onSelectMode(
                            if (enabled) SegmentationRenderMode.BACKGROUND_REMOVED
                            else SegmentationRenderMode.ORIGINAL
                        )
                    },
                    modifier = Modifier.testTag("segmentation_enable_switch")
                )
            }

            // 3 Render Modes: Mode A (Original), Mode B (BG Removed), Mode C (Custom BG)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeChip(
                    label = stringResource(R.string.segmentation_mode_original),
                    selected = mode == SegmentationRenderMode.ORIGINAL,
                    testTag = "mode_original_chip",
                    onClick = { onSelectMode(SegmentationRenderMode.ORIGINAL) },
                    modifier = Modifier.weight(1f)
                )
                ModeChip(
                    label = stringResource(R.string.segmentation_mode_bg_removed),
                    selected = mode == SegmentationRenderMode.BACKGROUND_REMOVED,
                    testTag = "mode_bg_removed_chip",
                    onClick = { onSelectMode(SegmentationRenderMode.BACKGROUND_REMOVED) },
                    modifier = Modifier.weight(1f)
                )
                ModeChip(
                    label = stringResource(R.string.segmentation_mode_custom_bg),
                    selected = mode == SegmentationRenderMode.CUSTOM_BACKGROUND,
                    testTag = "mode_custom_bg_chip",
                    onClick = { onSelectMode(SegmentationRenderMode.CUSTOM_BACKGROUND) },
                    modifier = Modifier.weight(1f)
                )
            }

            // Custom background selector when Mode C is active (or quick pick)
            if (mode == SegmentationRenderMode.CUSTOM_BACKGROUND) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.segmentation_bg_select_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CustomBackgroundPreset.entries.forEach { preset ->
                            val selected = preset == backgroundPreset
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .border(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable { onSelectPreset(preset) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("bg_preset_${preset.name.lowercase()}")
                            ) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Real-time measured performance telemetry
            PerformanceMetricsStrip(metrics = metrics)

            if (mode != SegmentationRenderMode.ORIGINAL) {
                OutlinedButton(
                    onClick = onReturnNormal,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("return_normal_video_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = stringResource(R.string.segmentation_return_normal),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentationStatusPill(metrics: SegmentationMetrics) {
    val (labelRes, dotColor) = when (metrics.status) {
        SegmentationStatus.IDLE -> R.string.segmentation_status_idle to MaterialTheme.colorScheme.onSurfaceVariant
        SegmentationStatus.INITIALIZING -> R.string.segmentation_status_init to MaterialTheme.colorScheme.primary
        SegmentationStatus.ACTIVE -> R.string.segmentation_status_active to HoloEmerald
        SegmentationStatus.THERMAL_DEGRADED -> R.string.segmentation_status_thermal to HoloAmber
        SegmentationStatus.ERROR -> R.string.segmentation_status_error to HoloRose
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(100))
            .background(HoloGlassSurface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(100))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = "${stringResource(labelRes)} • ${metrics.delegate.label}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        ),
        modifier = modifier
            .height(48.dp)
            .testTag(testTag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PerformanceMetricsStrip(metrics: SegmentationMetrics) {
    val infText = if (metrics.avgInferenceMs > 0f) {
        String.format(Locale.US, "%.1f ms", metrics.avgInferenceMs)
    } else {
        "--"
    }
    val fpsText = if (metrics.renderFps > 0f) {
        String.format(Locale.US, "%.0f / %.0f", metrics.segmentationFps, metrics.renderFps)
    } else {
        "--"
    }
    val resText = if (metrics.frameWidth > 0) {
        "${metrics.frameWidth}x${metrics.frameHeight}"
    } else {
        "--"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.7f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        MetricCell(label = "INFERENCE", value = infText)
        MetricCell(label = "SEG / OUT FPS", value = fpsText)
        MetricCell(label = "RES", value = resText)
        MetricCell(label = "FG MASK", value = "${metrics.foregroundCoveragePercent}%")
    }
}

@Composable
private fun MetricCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
fun TransparencyCheckerboard(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val tile = 18.dp.toPx()
        val light = Color(0xFF1A2438)
        val dark = Color(0xFF0E1524)
        val cols = (size.width / tile).toInt() + 1
        val rows = (size.height / tile).toInt() + 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                drawRect(
                    color = if ((r + c) % 2 == 0) light else dark,
                    topLeft = Offset(c * tile, r * tile),
                    size = Size(tile, tile)
                )
            }
        }
    }
}
