package com.example.core.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Manages call audio mode and speakerphone/earpiece routing, restoring prior device state on end.
 */
class AudioRouteManager(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var previousMode: Int? = null
    private var previousSpeakerOn: Boolean? = null
    private var isActive = false

    fun startCallAudio(speakerOn: Boolean = true) {
        if (!isActive) {
            previousMode = audioManager.mode
            @Suppress("DEPRECATION")
            previousSpeakerOn = audioManager.isSpeakerphoneOn
            isActive = true
        }
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeakerphoneEnabled(speakerOn)
    }

    fun setSpeakerphoneEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = if (enabled) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            } else {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            }
            val device = audioManager.availableCommunicationDevices
                .firstOrNull { it.type == targetType }
            if (device != null) {
                audioManager.setCommunicationDevice(device)
                return
            }
        }
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = enabled
    }

    fun stopCallAudio() {
        if (!isActive) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
        }
        previousSpeakerOn?.let {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = it
        }
        previousMode?.let { audioManager.mode = it }
        previousMode = null
        previousSpeakerOn = null
        isActive = false
    }
}
