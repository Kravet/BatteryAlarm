package com.example.batteryalarm.domain

interface AlarmSoundPlayer {
    fun startLooping(reason: AlarmStartReason)

    fun stop()
}
