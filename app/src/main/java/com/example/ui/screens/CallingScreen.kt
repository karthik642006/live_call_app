package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.call.CallSessionState
import com.example.core.call.ConnectionPhase
import com.example.core.room.RoomCodeGenerator
import com.example.core.segmentation.CustomBackgroundPreset
import com.example.core.segmentation.SegmentationMetrics
import com.example.core.segmentation.SegmentationRenderMode
import com.example.ui.components.CallControlsBar
import com.example.ui.components.ConnectionStatusBadge
import com.example.ui.components.VideoSurface
import com.example.ui.theme.HoloEmerald
import com.example.ui.theme.HoloGlassSurface
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.VideoTrack
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun CallingScreen(
    session: CallSessionState,
    localVideoTrack: VideoTrack?,
    remoteVideoTrack: VideoTrack?,
    previewBitmap: Bitmap?,
    eglBaseContext: EglBase.Context,
    segmentationMode: SegmentationRenderMode,
    backgroundPreset: CustomBackgroundPreset,
    segmentationMetrics: SegmentationMetrics,
    onSelectSegmentationMode: (SegmentationRenderMode) -> Unit,
    onSelectBackgroundPreset: (CustomBackgroundPreset) -> Unit,
    onEnterAr: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onRetry: () -> Unit,
    onEndCall: () -> Unit
) {
    BackHandler(onBack = onEndCall)

    var showSegmentationPanel by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(session.callConnectedAtMillis, session.phase) {
        val connectedAt = session.callConnectedAtMillis ?: return@LaunchedEffect
        while (session.phase == ConnectionPhase.CONNECTED || session.phase == ConnectionPhase.RECONNECTING) {
            elapsedSeconds = ((System.currentTimeMillis() - connectedAt) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val density = LocalDensity.current
        val pipWidthDp = 112.dp
        val pipHeightDp = 160.dp
        val maxDragX = with(density) { (maxWidth - pipWidthDp - 32.dp).toPx() }.coerceAtLeast(0f)
        val maxDragY = with(density) { (maxHeight - pipHeightDp - 200.dp).toPx() }.coerceAtLeast(0f)
        var pipOffsetX by remember { mutableFloatStateOf(0f) }
        var pipOffsetY by remember { mutableFloatStateOf(0f) }

        // Main full-bleed remote video
        if (remoteVideoTrack != null) {
            VideoSurface(
                videoTrack = remoteVideoTrack,
                eglBaseContext = eglBaseContext,
                mirror = false,
                isOverlay = false,
                contentDescriptionText = stringResource(R.string.cd_remote_video),
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (session.phase == ConnectionPhase.FAILED) {
                    Text(
                        text = session.errorMessage ?: stringResource(R.string.status_failed),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = onRetry,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("call_retry_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(text = stringResource(R.string.action_retry))
                    }
                } else {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = when (session.phase) {
                            ConnectionPhase.RECONNECTING -> stringResource(R.string.status_reconnecting)
                            ConnectionPhase.CONNECTED -> stringResource(R.string.remote_camera_off)
                            else -> stringResource(R.string.status_connecting)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Top overlay bar (status + AI BG pill + room code + duration)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ConnectionStatusBadge(phase = session.phase)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val aiActive = segmentationMode != SegmentationRenderMode.ORIGINAL
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(100))
                        .background(
                            if (aiActive) MaterialTheme.colorScheme.primaryContainer else HoloGlassSurface
                        )
                        .border(
                            1.dp,
                            if (aiActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                            RoundedCornerShape(100)
                        )
                        .clickable { showSegmentationPanel = !showSegmentationPanel }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("in_call_segmentation_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = stringResource(R.string.cd_segmentation_toggle),
                        tint = if (aiActive) HoloEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (aiActive && segmentationMetrics.avgInferenceMs > 0f) {
                            String.format(Locale.US, "AI %.0fms", segmentationMetrics.avgInferenceMs)
                        } else if (aiActive) {
                            "AI ON"
                        } else {
                            "AI BG"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (aiActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }

                // Enter AR Telepresence mode CTA (enabled whenever remote media or connected call is ready)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(100))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(100))
                        .clickable(onClick = onEnterAr)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("enter_ar_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ViewInAr,
                        contentDescription = stringResource(R.string.cd_enter_ar),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_enter_ar),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (session.callConnectedAtMillis != null) {
                    val mins = elapsedSeconds / 60
                    val secs = elapsedSeconds % 60
                    Text(
                        text = "%02d:%02d".format(mins, secs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(100))
                            .background(HoloGlassSurface)
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                RoundedCornerShape(100)
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                session.roomId?.let { id ->
                    Text(
                        text = RoomCodeGenerator.formatForDisplay(id),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(100))
                            .background(HoloGlassSurface)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Draggable floating local preview window (supports live checkerboard verification in Mode B)
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 68.dp, end = 16.dp)
                .offset { IntOffset(pipOffsetX.roundToInt(), pipOffsetY.roundToInt()) }
                .size(width = pipWidthDp, height = pipHeightDp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .border(
                    width = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(18.dp)
                )
                .pointerInput(maxDragX, maxDragY) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        pipOffsetX = (pipOffsetX + dragAmount.x).coerceIn(-maxDragX, 0f)
                        pipOffsetY = (pipOffsetY + dragAmount.y).coerceIn(0f, maxDragY)
                    }
                }
        ) {
            if (localVideoTrack != null && session.isCameraEnabled) {
                if (segmentationMode == SegmentationRenderMode.BACKGROUND_REMOVED && previewBitmap != null) {
                    TransparencyCheckerboard(modifier = Modifier.fillMaxSize())
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.cd_local_video),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { scaleX = if (session.isFrontCamera) -1f else 1f }
                    )
                } else {
                    VideoSurface(
                        videoTrack = localVideoTrack,
                        eglBaseContext = eglBaseContext,
                        mirror = session.isFrontCamera,
                        isOverlay = true,
                        contentDescriptionText = stringResource(R.string.cd_local_video),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideocamOff,
                        contentDescription = stringResource(R.string.local_camera_off),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.local_camera_off),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Bottom floating AI Segmentation tray + CallControlsBar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AnimatedVisibility(visible = showSegmentationPanel) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(HoloGlassSurface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.segmentation_preview_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (segmentationMetrics.avgInferenceMs > 0f) {
                                String.format(
                                    Locale.US,
                                    "%s • %.1fms • %.0f FPS",
                                    segmentationMetrics.delegate.label,
                                    segmentationMetrics.avgInferenceMs,
                                    segmentationMetrics.renderFps
                                )
                            } else {
                                segmentationMetrics.delegate.label
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SegmentationRenderMode.entries.forEach { mode ->
                            val selected = mode == segmentationMode
                            val label = when (mode) {
                                SegmentationRenderMode.ORIGINAL -> stringResource(R.string.segmentation_mode_original)
                                SegmentationRenderMode.BACKGROUND_REMOVED -> stringResource(R.string.segmentation_mode_bg_removed)
                                SegmentationRenderMode.CUSTOM_BACKGROUND -> stringResource(R.string.segmentation_mode_custom_bg)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .clickable { onSelectSegmentationMode(mode) }
                                    .testTag("in_call_mode_${mode.name.lowercase()}")
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (segmentationMode == SegmentationRenderMode.CUSTOM_BACKGROUND) {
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
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surfaceVariant
                                        )
                                        .border(
                                            1.dp,
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outlineVariant,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable { onSelectBackgroundPreset(preset) }
                                        .padding(horizontal = 10.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = preset.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            CallControlsBar(
                isMuted = session.isMuted,
                isCameraEnabled = session.isCameraEnabled,
                isSpeakerOn = session.isSpeakerOn,
                onToggleMute = onToggleMute,
                onToggleCamera = onToggleCamera,
                onSwitchCamera = onSwitchCamera,
                onToggleSpeaker = onToggleSpeaker,
                onEndCall = onEndCall
            )
        }
    }
}
