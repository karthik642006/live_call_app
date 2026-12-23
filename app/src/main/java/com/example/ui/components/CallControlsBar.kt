package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.HoloGlassSurface

/**
 * Floating translucent control dock with guaranteed >=48dp touch targets.
 */
@Composable
fun CallControlsBar(
    isMuted: Boolean,
    isCameraEnabled: Boolean,
    isSpeakerOn: Boolean,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(36.dp))
            .background(HoloGlassSurface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(36.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ControlIconButton(
            icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
            label = stringResource(if (isMuted) R.string.action_unmute else R.string.action_mute),
            contentDescription = stringResource(R.string.cd_mute_toggle),
            active = !isMuted,
            testTag = "mute_toggle_button",
            onClick = onToggleMute
        )
        ControlIconButton(
            icon = if (isCameraEnabled) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
            label = stringResource(if (isCameraEnabled) R.string.action_camera_off else R.string.action_camera_on),
            contentDescription = stringResource(R.string.cd_camera_toggle),
            active = isCameraEnabled,
            testTag = "camera_toggle_button",
            onClick = onToggleCamera
        )
        ControlIconButton(
            icon = Icons.Rounded.Cameraswitch,
            label = stringResource(R.string.action_switch_camera),
            contentDescription = stringResource(R.string.cd_switch_camera),
            active = true,
            testTag = "switch_camera_button",
            onClick = onSwitchCamera
        )
        ControlIconButton(
            icon = if (isSpeakerOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.PhoneInTalk,
            label = stringResource(if (isSpeakerOn) R.string.action_speaker else R.string.action_earpiece),
            contentDescription = stringResource(R.string.cd_audio_output),
            active = isSpeakerOn,
            testTag = "speaker_toggle_button",
            onClick = onToggleSpeaker
        )

        // End call primary destructive CTA
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            IconButton(
                onClick = onEndCall,
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .testTag("end_call_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.CallEnd,
                    contentDescription = stringResource(R.string.cd_end_call),
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.action_end_call).substringBefore(" "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun ControlIconButton(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val containerColor: Color = if (active) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
    }
    val contentColor: Color = if (active) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.background
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(
            onClick = onClick,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor
            ),
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .testTag(testTag)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label.substringBefore(" "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
