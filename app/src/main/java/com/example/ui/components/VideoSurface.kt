package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Lifecycle-safe Jetpack Compose host for a WebRTC [SurfaceViewRenderer].
 * Automatically attaches/detaches tracks and releases EGL resources on dispose.
 */
@Composable
fun VideoSurface(
    videoTrack: VideoTrack?,
    eglBaseContext: EglBase.Context,
    mirror: Boolean,
    isOverlay: Boolean,
    contentDescriptionText: String,
    modifier: Modifier = Modifier,
    scalingType: RendererCommon.ScalingType = RendererCommon.ScalingType.SCALE_ASPECT_FILL
) {
    val context = LocalContext.current
    var boundTrack by remember { mutableStateOf<VideoTrack?>(null) }
    val renderer = remember(eglBaseContext, isOverlay) {
        SurfaceViewRenderer(context).apply {
            init(eglBaseContext, null)
            setScalingType(scalingType)
            setEnableHardwareScaler(true)
            setMirror(mirror)
            setZOrderMediaOverlay(isOverlay)
        }
    }

    DisposableEffect(renderer, videoTrack) {
        if (boundTrack !== videoTrack) {
            boundTrack?.removeSink(renderer)
            videoTrack?.addSink(renderer)
            boundTrack = videoTrack
        }
        onDispose {
            boundTrack?.removeSink(renderer)
            boundTrack = null
        }
    }

    DisposableEffect(renderer) {
        onDispose {
            runCatching { renderer.release() }
        }
    }

    AndroidView(
        factory = { renderer },
        update = { view ->
            view.setMirror(mirror)
            view.setScalingType(scalingType)
        },
        modifier = modifier.semantics {
            contentDescription = contentDescriptionText
        }
    )
}
