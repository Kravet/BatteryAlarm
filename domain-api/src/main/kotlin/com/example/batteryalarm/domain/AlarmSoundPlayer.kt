package com.example.batteryalarm.domain

interface AlarmSoundPlayer {
    /** Returns true when the playback request starts. */
    fun startLooping(reason: AlarmStartReason, alarmId: String? = null): Boolean

    fun stop()
}
