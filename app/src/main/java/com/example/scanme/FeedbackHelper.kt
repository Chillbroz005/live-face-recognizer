package com.example.scanme

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import java.util.Locale

class FeedbackHelper(private val context: Context) {

    var isSoundEnabled: Boolean = true
    var isVibrationEnabled: Boolean = true
    var isVoiceEnabled: Boolean = true
    var soundUriString: String? = null

    private var activeRingtone: Ringtone? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    isTtsReady = true
                }
            }
        } catch (_: Exception) {
        }
    }

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun playTone() {
        if (!isSoundEnabled) return
        try {
            activeRingtone?.stop()
            val uri = if (!soundUriString.isNullOrBlank()) {
                Uri.parse(soundUriString)
            } else {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            }
            val ringtone = RingtoneManager.getRingtone(context, uri)
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    ringtone.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                }
                ringtone.play()
                activeRingtone = ringtone
            }
        } catch (_: Exception) {
        }
    }

    fun vibrate() {
        if (!isVibrationEnabled) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(120)
            }
        } catch (_: Exception) {
        }
    }

    fun speakName(name: String) {
        if (!isVoiceEnabled || !isTtsReady || name.isBlank()) return
        try {
            tts?.speak(name, TextToSpeech.QUEUE_FLUSH, null, "face_match_$name")
        } catch (_: Exception) {
        }
    }

    fun triggerMatchFeedback(personName: String? = null) {
        playTone()
        vibrate()
        if (!personName.isNullOrBlank()) {
            speakName(personName)
        }
    }

    fun release() {
        try {
            activeRingtone?.stop()
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
    }
}
