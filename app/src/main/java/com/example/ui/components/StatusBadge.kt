package com.example.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.call.ConnectionPhase
import com.example.ui.theme.HoloAmber
import com.example.ui.theme.HoloEmerald
import com.example.ui.theme.HoloGlassSurface

@Composable
fun ConnectionStatusBadge(
    phase: ConnectionPhase,
    isReceiverRinging: Boolean = false,
    modifier: Modifier = Modifier
) {
    val labelRes = when {
        phase == ConnectionPhase.WAITING_FOR_RECEIVER && isReceiverRinging -> R.string.status_ringing
        phase == ConnectionPhase.IDLE -> R.string.status_idle
        phase == ConnectionPhase.CREATING_CALL -> R.string.status_creating
        phase == ConnectionPhase.WAITING_FOR_RECEIVER -> R.string.status_waiting
        phase == ConnectionPhase.JOINING_CALL -> R.string.status_joining
        phase == ConnectionPhase.INCOMING_CALL -> R.string.status_incoming
        phase == ConnectionPhase.ACCEPTING_CALL -> R.string.status_accepting
        phase == ConnectionPhase.CONNECTING -> R.string.status_connecting
        phase == ConnectionPhase.CONNECTED -> R.string.status_connected
        phase == ConnectionPhase.RECONNECTING -> R.string.status_reconnecting
        phase == ConnectionPhase.REJECTED -> R.string.status_rejected
        phase == ConnectionPhase.FAILED -> R.string.status_failed
        phase == ConnectionPhase.ENDED -> R.string.status_ended
        else -> R.string.status_idle
    }

    val dotColor: Color = when {
        phase == ConnectionPhase.CONNECTED -> HoloEmerald
        phase == ConnectionPhase.RECONNECTING -> HoloAmber
        phase == ConnectionPhase.WAITING_FOR_RECEIVER && isReceiverRinging -> HoloEmerald
        phase == ConnectionPhase.INCOMING_CALL || phase == ConnectionPhase.ACCEPTING_CALL -> HoloEmerald
        phase == ConnectionPhase.FAILED || phase == ConnectionPhase.REJECTED -> MaterialTheme.colorScheme.error
        phase == ConnectionPhase.ENDED -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }

    val shouldPulse = phase == ConnectionPhase.CONNECTED ||
        phase == ConnectionPhase.WAITING_FOR_RECEIVER ||
        phase == ConnectionPhase.INCOMING_CALL ||
        phase == ConnectionPhase.ACCEPTING_CALL ||
        phase == ConnectionPhase.CONNECTING ||
        phase == ConnectionPhase.RECONNECTING ||
        phase == ConnectionPhase.CREATING_CALL

    val pulseAlpha by rememberInfiniteTransition(label = "status_dot").animateFloat(
        initialValue = if (shouldPulse) 0.45f else 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot_alpha"
    )

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(100))
            .background(HoloGlassSurface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), RoundedCornerShape(100))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .alpha(pulseAlpha)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun IceModeChip(
    hasTurnConfigured: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val interactiveModifier = if (onClick != null) {
        modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(100))
            .clickable(onClick = onClick)
    } else {
        modifier.clip(RoundedCornerShape(100))
    }

    Row(
        modifier = interactiveModifier
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(100))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(
                    if (hasTurnConfigured) HoloEmerald else MaterialTheme.colorScheme.primary
                )
        )
        Text(
            text = "${stringResource(R.string.ice_config_label)}: " +
                stringResource(if (hasTurnConfigured) R.string.ice_stun_turn else R.string.ice_stun_only),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (onClick != null) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = stringResource(R.string.cd_network_settings),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
