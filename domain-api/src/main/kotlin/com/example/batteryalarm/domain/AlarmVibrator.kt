package com.example.batteryalarm.domain

interface AlarmVibrator {
    fun startLooping(reason: AlarmStartReason)

    fun stop()
}
