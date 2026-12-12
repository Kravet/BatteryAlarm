package com.example.batteryalarm.domain

interface AlarmController {
    val state: AlarmState

    suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult

    suspend fun startAlarm(reason: AlarmStartReason, alarmId: String): AlarmStartResult =
        startAlarm(reason)

    fun stopAlarm(reason: AlarmStopReason): AlarmStopResult

    fun stopAlarm(reason: AlarmStopReason, expectedAlarmId: String): AlarmStopResult =
        if ((state as? AlarmState.Active)?.alarmId == expectedAlarmId) {
            stopAlarm(reason)
        } else {
            AlarmStopResult.Superseded
        }
}
