package com.example.batteryalarm.domain

interface AlarmVibrator {
    /** Returns true when a vibration request is submitted. */
    fun startLooping(reason: AlarmStartReason, alarmId: String? = null): Boolean

    fun stop()
}
