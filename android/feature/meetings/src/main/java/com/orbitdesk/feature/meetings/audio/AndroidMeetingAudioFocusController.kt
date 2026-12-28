package com.orbitdesk.feature.meetings.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.orbitdesk.feature.meetings.model.AudioOutputRoute

/**
 * Lifecycle-safe Android AudioFocus & routing controller for OrbitDesk voice/video meetings.
 * Always calls [release] on meeting leave/end to prevent stuck `MODE_IN_COMMUNICATION` or leaks.
 */
interface MeetingAudioControllerPort {
    fun acquireCommunicationFocus(initialRoute: AudioOutputRoute): Boolean
    fun selectRoute(route: AudioOutputRoute)
    fun release()
}

class NoOpMeetingAudioController : MeetingAudioControllerPort {
    override fun acquireCommunicationFocus(initialRoute: AudioOutputRoute): Boolean = true
    override fun selectRoute(route: AudioOutputRoute) {}
    override fun release() {}
}

class AndroidMeetingAudioFocusController(
    context: Context,
) : MeetingAudioControllerPort {
    private val appContext = context.applicationContext
    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var focusHeld: Boolean = false

    override fun acquireCommunicationFocus(initialRoute: AudioOutputRoute): Boolean {
        val am = audioManager ?: return false
        previousAudioMode = am.mode
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                null,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        focusHeld = granted
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        selectRoute(initialRoute)
        return granted
    }

    override fun selectRoute(route: AudioOutputRoute) {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = when (route) {
                AudioOutputRoute.SPEAKERPHONE -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                AudioOutputRoute.EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                AudioOutputRoute.BLUETOOTH -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                AudioOutputRoute.WIRED_HEADSET -> AudioDeviceInfo.TYPE_WIRED_HEADSET
            }
            val match = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
            if (match != null) {
                am.setCommunicationDevice(match)
            }
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = (route == AudioOutputRoute.SPEAKERPHONE)
        }
    }

    override fun release() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
        am.mode = previousAudioMode
        focusHeld = false
    }
}
