package com.example.batteryalarm.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.AppErrorReporter
import com.example.batteryalarm.analytics.recordSafely as recordErrorSafely
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.domain.AlarmSoundPlayer
import com.example.batteryalarm.domain.AlarmSoundSession
import com.example.batteryalarm.domain.AlarmSoundSessionPlayback
import com.example.batteryalarm.domain.AlarmStartReason

class AndroidAlarmSoundPlayer(
    private val context: Context,
    private val session: AlarmSoundSession,
    private val analytics: AppAnalytics,
    private val errorReporter: AppErrorReporter,
) : AlarmSoundPlayer {
    private val lock = Any()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var mediaPlayer: MediaPlayer? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    override fun startLooping(reason: AlarmStartReason, alarmId: String?): Boolean =
        synchronized(lock) {
            stopLocked()
            val alarmUri = defaultAlarmUri()
            if (alarmUri == null) {
                Log.w(TAG, "No default alarm sound available")
                analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_SOUND, STATUS_UNAVAILABLE, alarmId) }
                return@synchronized false
            }

            requestAudioFocus()
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(alarmAudioAttributes())
                player.setDataSource(context, alarmUri)
                player.isLooping = true
                player.setOnErrorListener { source, what, extra ->
                    synchronized(lock) {
                        if (mediaPlayer === source) {
                            Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                            analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_SOUND, STATUS_ERROR, alarmId) }
                            stopLocked()
                        }
                        true
                    }
                }
                player.prepare()
                mediaPlayer = player
                session.start(
                    MediaPlayerPlayback(
                        player = player,
                        onStarted = {
                            analytics.recordSafely {
                                logAlarmOutputResult(reason.analyticsValue(), OUTPUT_SOUND, STATUS_PLAYBACK_REQUESTED, alarmId)
                            }
                        },
                    ),
                )
                Log.d(TAG, "Started looping alarm sound uri=$alarmUri")
                true
            } catch (exception: Exception) {
                Log.e(TAG, "Failed to start alarm sound", exception)
                analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_SOUND, STATUS_ERROR, alarmId) }
                errorReporter.recordErrorSafely("alarm_sound_start", exception)
                if (mediaPlayer !== player) player.release()
                stopLocked()
                false
            }
        }

    override fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        session.stop()
        mediaPlayer = null
        abandonAudioFocus()
    }

    private fun defaultAlarmUri(): Uri? =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI

    private fun alarmAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(alarmAudioAttributes())
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_ALARM,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { request ->
                audioManager.abandonAudioFocusRequest(request)
            }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    private class MediaPlayerPlayback(
        private val player: MediaPlayer,
        private val onStarted: () -> Unit,
    ) : AlarmSoundSessionPlayback {
        override fun beginLoopingFromSilence() {
            player.setVolume(0f, 0f)
            player.start()
            onStarted()
        }

        override fun setVolume(volume: Float) {
            player.setVolume(volume, volume)
        }

        override fun tearDown() {
            player.runCatching {
                if (isPlaying) {
                    stop()
                }
                release()
            }
        }
    }

    companion object {
        private const val TAG = "AndroidAlarmSoundPlayer"
        private const val OUTPUT_SOUND = "sound"
        private const val STATUS_UNAVAILABLE = "unavailable"
        private const val STATUS_PLAYBACK_REQUESTED = "playback_requested"
        private const val STATUS_ERROR = "error"
    }
}

private fun AlarmStartReason.analyticsValue(): String = when (this) {
    AlarmStartReason.SystemLowBattery -> "system_low_battery"
    AlarmStartReason.TestAlarmFlow -> "test"
}
