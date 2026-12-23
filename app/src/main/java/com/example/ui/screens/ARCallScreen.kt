package com.example.ui.screens

import android.app.Activity
import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.core.ar.ARInteractionController
import com.example.core.ar.ARPlacementState
import com.example.core.ar.ARSessionStatus
import com.example.core.ar.ARUiState
import com.example.core.ar.HumanARRenderer
import com.example.core.call.CallSessionState
import com.example.ui.components.ConnectionStatusBadge
import com.example.ui.theme.HoloAmber
import com.example.ui.theme.HoloEmerald
import com.example.ui.theme.HoloGlassSurface
import com.example.ui.theme.MonoFontFamily
import java.util.Locale
import kotlin.math.abs

@Composable
fun ARCallScreen(
    session: CallSessionState,
    arState: ARUiState,
    arController: ARInteractionController,
    onExitAr: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEndCall: () -> Unit
) {
    BackHandler(onBack = onExitAr)

    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current

    val arRenderer = remember(arController) { HumanARRenderer(context, arController) }
    var glSurfaceViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(arController, arRenderer) {
        arController.attachRenderer(arRenderer)
        onDispose {
            arController.attachRenderer(null)
            glSurfaceViewRef?.onPause()
        }
    }

    DisposableEffect(lifecycleOwner, glSurfaceViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    arController.resumeArSession(activity)
                    glSurfaceViewRef?.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glSurfaceViewRef?.onPause()
                    arController.pauseArSession()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isUnavailable = arState.sessionStatus == ARSessionStatus.UNSUPPORTED ||
        arState.sessionStatus == ARSessionStatus.ERROR ||
        arState.sessionStatus == ARSessionStatus.INSTALL_REQUIRED

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (!isUnavailable) {
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        preserveEGLContextOnPause = true
                        setEGLContextClientVersion(2)
                        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                        setRenderer(arRenderer)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        glSurfaceViewRef = this
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(arController, arState.placement.isPlaced) {
                        val touchSlop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downX = down.position.x
                            val downY = down.position.y
                            var totalMove = 0f
                            var multiTouchUsed = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val activeCount = event.changes.count { it.pressed }
                                if (activeCount >= 2) {
                                    multiTouchUsed = true
                                    val zoom = event.calculateZoom()
                                    val rot = event.calculateRotation()
                                    if (abs(zoom - 1f) > 0.004f) {
                                        arController.onPinchScale(zoom)
                                    }
                                    if (abs(rot) > 0.35f) {
                                        arController.onRotateYaw(-rot)
                                    }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else if (activeCount == 1) {
                                    val change = event.changes.firstOrNull { it.pressed }
                                    if (change != null && change.positionChanged()) {
                                        val dx = change.position.x - downX
                                        val dy = change.position.y - downY
                                        totalMove = kotlin.math.hypot(dx, dy)
                                        if (!multiTouchUsed && totalMove > touchSlop && arState.placement.isPlaced) {
                                            val centroid = event.calculateCentroid(useCurrent = true)
                                            arController.onDragReposition(centroid.x, centroid.y)
                                        }
                                        change.consume()
                                    }
                                } else {
                                    if (!multiTouchUsed && totalMove <= touchSlop) {
                                        arController.onTap(downX, downY)
                                    }
                                    break
                                }
                            }
                        }
                    }
            )
        }

        // Top spatial HUD: connection + depth/AR status + live measured telemetry + Exit AR
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ConnectionStatusBadge(phase = session.phase)
                    ARStatusChip(arState = arState)
                }

                Row(
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(100))
                        .background(HoloGlassSurface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(100))
                        .clickable(onClick = onExitAr)
                        .padding(horizontal = 14.dp)
                        .testTag("exit_ar_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_exit_ar),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.action_exit_ar),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Live measured metrics bar (never displays fabricated values)
            val m = arState.metrics
            val fpsText = if (m.arRenderFps > 0.5f) String.format(Locale.US, "%.0f FPS", m.arRenderFps) else "-- FPS"
            val kbpsText = if (m.networkKbps > 0) "${m.networkKbps} kbps" else "-- kbps"
            val segText = if (m.segmentationLatencyMs > 0.1f) {
                String.format(Locale.US, "%.0fms", m.segmentationLatencyMs)
            } else {
                "-- ms"
            }
            val transportLabel = when {
                m.isPackedAlphaTransport -> stringResource(R.string.ar_alpha_packed_label)
                m.isLocalFallbackSegmentation -> stringResource(R.string.ar_local_fallback_label)
                else -> "WebRTC"
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(100))
                    .background(HoloGlassSurface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(100))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$fpsText • $kbpsText • $segText",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = transportLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Non-intrusive surface guidance / scale readout pill
            if (!isUnavailable) {
                val placementText = if (arState.placement.isPlaced) {
                    String.format(
                        Locale.US,
                        "Est. %.2f m • %.1f m away • %s",
                        arState.placement.effectiveHeightMeters,
                        arState.placement.distanceFromCameraMeters,
                        arState.environment.guidanceText
                    )
                } else {
                    arState.environment.guidanceText
                }
                Text(
                    text = placementText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(HoloGlassSurface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("ar_guidance_pill")
                )
            }
        }

        // Graceful ARCore unsupported/unavailable fallback card
        if (isUnavailable) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(HoloGlassSurface)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(24.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ViewInAr,
                    contentDescription = null,
                    tint = HoloAmber,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = stringResource(R.string.ar_unavailable_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = arState.errorMessage
                        ?: arState.statusDetail
                        ?: "ARCore is unavailable on this device. Your audio and 2D video call remain active.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onExitAr,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("ar_fallback_return_button")
                ) {
                    Text(text = stringResource(R.string.action_return_normal_call))
                }
                if (arState.sessionStatus == ARSessionStatus.ERROR ||
                    arState.sessionStatus == ARSessionStatus.INSTALL_REQUIRED
                ) {
                    OutlinedButton(
                        onClick = { arController.resumeArSession(activity) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(text = stringResource(R.string.action_retry))
                    }
                }
            }
        }

        // Bottom spatial placement controls + preserved audio/end-call dock
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AnimatedVisibility(visible = arState.showFineTuningControls && !isUnavailable) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(HoloGlassSurface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(20.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${stringResource(R.string.ar_scale_label)} (${
                                String.format(Locale.US, "%.2fx • Est %.2fm", arState.placement.scaleFactor, arState.placement.effectiveHeightMeters)
                            })",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Slider(
                        value = arState.placement.scaleFactor,
                        onValueChange = arController::setScaleFactor,
                        valueRange = ARPlacementState.MIN_SCALE..ARPlacementState.MAX_SCALE
                    )

                    Text(
                        text = "${stringResource(R.string.ar_height_offset_label)} (${
                            String.format(Locale.US, "%+.2f m", arState.placement.verticalOffsetMeters)
                        })",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Slider(
                        value = arState.placement.verticalOffsetMeters,
                        onValueChange = arController::setVerticalOffsetMeters,
                        valueRange = ARPlacementState.MIN_VERTICAL_OFFSET_M..ARPlacementState.MAX_VERTICAL_OFFSET_M
                    )

                    if (arState.metrics.depthOcclusionSupported) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.ar_occlusion_toggle_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Switch(
                                checked = arState.metrics.depthOcclusionEnabledByUser,
                                onCheckedChange = arController::toggleDepthOcclusion
                            )
                        }
                    }
                }
            }

            if (!isUnavailable) {
                Row(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(HoloGlassSurface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!arState.placement.isPlaced) {
                        Button(
                            onClick = arController::placeAtScreenCenter,
                            enabled = arState.environment.reticleReadyToPlace || arState.environment.hasValidFloorCandidate,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("ar_place_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CenterFocusStrong,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(text = stringResource(R.string.action_place_caller))
                        }
                    } else {
                        ARActionPill(
                            icon = Icons.Rounded.DeleteOutline,
                            label = stringResource(R.string.action_remove_ar_human),
                            active = false,
                            testTag = "ar_remove_button",
                            onClick = arController::removePlacedHuman
                        )
                        ARActionPill(
                            icon = Icons.Rounded.Refresh,
                            label = stringResource(R.string.action_reset_ar_transform),
                            active = false,
                            testTag = "ar_reset_button",
                            onClick = arController::resetPlacementTransforms
                        )
                    }

                    ARActionPill(
                        icon = Icons.Rounded.Tune,
                        label = stringResource(R.string.action_fine_tune_ar),
                        active = arState.showFineTuningControls,
                        testTag = "ar_tune_button",
                        onClick = arController::toggleFineTuningControls
                    )
                }
            }

            // Compact active-call audio & end-call bar
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(32.dp))
                    .background(HoloGlassSurface)
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(32.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onToggleMute,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (!session.isMuted) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        contentColor = if (!session.isMuted) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.background
                        }
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .testTag("ar_mute_button")
                ) {
                    Icon(
                        imageVector = if (session.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = stringResource(R.string.cd_mute_toggle)
                    )
                }

                IconButton(
                    onClick = onToggleSpeaker,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (session.isSpeakerOn) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        contentColor = if (session.isSpeakerOn) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.background
                        }
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .testTag("ar_speaker_button")
                ) {
                    Icon(
                        imageVector = if (session.isSpeakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.PhoneInTalk,
                        contentDescription = stringResource(R.string.cd_audio_output)
                    )
                }

                IconButton(
                    onClick = onEndCall,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .testTag("ar_end_call_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = stringResource(R.string.cd_end_call)
                    )
                }
            }
        }
    }
}

@Composable
private fun ARStatusChip(arState: ARUiState) {
    val metrics = arState.metrics
    val label = when {
        metrics.depthOcclusionSupported && metrics.depthOcclusionActive -> stringResource(R.string.ar_depth_on)
        metrics.depthOcclusionSupported -> stringResource(R.string.ar_depth_off)
        else -> stringResource(R.string.ar_depth_unsupported)
    }
    val tint = when {
        metrics.depthOcclusionActive -> HoloEmerald
        arState.environment.isLowLight -> HoloAmber
        else -> MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(100))
            .background(HoloGlassSurface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(100))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Layers,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ARActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (active) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .border(
                1.dp,
                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}
