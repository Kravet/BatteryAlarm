package com.example.batteryalarm.domain

interface AlarmController {
    val state: AlarmState

    suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult

    suspend fun startAlarm(reason: AlarmStartReason, alarmId: String): AlarmStartResult =
        startAlarm(reason)

    suspend fun startAlarmWithOutcome(reason: AlarmStartReason, alarmId: String): AlarmStartOutcome =
        AlarmStartOutcome(Result.success(startAlarm(reason, alarmId)))

    fun stopAlarm(reason: AlarmStopReason): AlarmStopResult

    fun stopAlarm(reason: AlarmStopReason, expectedAlarmId: String): AlarmStopResult =
        if ((state as? AlarmState.Active)?.alarmId == expectedAlarmId) {
            stopAlarm(reason)
        } else {
            AlarmStopResult.Superseded
        }
}

/** A committed replacement is independent of whether the requested start succeeds. */
data class AlarmStartOutcome(
    val result: Result<AlarmStartResult>,
    val replacedAlarm: AlarmState.Active? = null,
)
