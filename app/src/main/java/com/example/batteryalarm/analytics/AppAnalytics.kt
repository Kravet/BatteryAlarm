package com.example.batteryalarm.analytics

interface AppAnalytics {
    fun logAlarmToggled(enabled: Boolean)

    fun logNotificationPermissionDenied()

    fun logTestAlarmStarted()

    fun logTestAlarmFailed()

    fun logAlarmStarted(reason: String, hourOfDay: Int)

    fun logAlarmStartBlocked(source: String, result: String)

    fun logAlarmStartFailed(source: String, reason: String)

    fun logAlarmStopped(reason: String, durationSec: Long?)

    fun logBatteryLowReceived()

    fun logPowerConnectedReceived()

    fun logAlarmScreenForeground(reason: String)

    fun logAlarmDismissRequested(source: String)

    fun logAlarmOutputResult(source: String, output: String, status: String)

    fun logMonitoringStateChanged(state: String)

    fun logMonitoringLaunch(trigger: String, outcome: String, reason: String?, appVisibility: String)

    fun logMonitoringDesiredActual(desired: Boolean, actual: String)

    fun logMonitoringServiceLifecycle(event: String, appVisibility: String)

    fun logMonitoringInterruption(reason: String)

    fun logUpdateAvailableShown(version: String)

    fun logUpdateClicked(version: String)
}

inline fun AppAnalytics.recordSafely(record: AppAnalytics.() -> Unit) {
    try {
        record()
    } catch (_: Exception) {
        // Diagnostics must not affect alarm behavior.
    }
}
