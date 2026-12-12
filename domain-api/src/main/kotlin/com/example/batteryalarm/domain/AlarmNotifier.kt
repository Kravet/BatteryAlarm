package com.example.batteryalarm.domain

interface AlarmNotifier {
    /** Returns true when a notification request is submitted. */
    fun showAlarmStarted(reason: AlarmStartReason, alarmId: String? = null): Boolean

    fun clearAlarm()
}
