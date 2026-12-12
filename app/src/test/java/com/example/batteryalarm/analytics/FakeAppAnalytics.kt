package com.example.batteryalarm.analytics

class FakeAppAnalytics : AppAnalytics {
    val alarmToggled = mutableListOf<Boolean>()
    var notificationPermissionDeniedCount = 0
    var testAlarmStartedCount = 0
    var testAlarmFailedCount = 0
    val alarmStarted = mutableListOf<Pair<String, Int>>()
    val alarmStartBlocked = mutableListOf<Pair<String, String>>()
    val alarmStartFailed = mutableListOf<Pair<String, String>>()
    val alarmStopped = mutableListOf<Pair<String, Long?>>()
    var batteryLowReceivedCount = 0
    var powerConnectedReceivedCount = 0
    val alarmScreenForeground = mutableListOf<String>()
    val alarmDismissRequested = mutableListOf<String>()
    val alarmOutputResults = mutableListOf<Triple<String, String, String>>()
    val monitoringStates = mutableListOf<String>()
    val monitoringLaunches = mutableListOf<Triple<String, String, String?>>()
    val monitoringLaunchVisibilities = mutableListOf<String>()
    val monitoringDesiredActual = mutableListOf<Pair<Boolean, String>>()
    val monitoringLifecycles = mutableListOf<Pair<String, String>>()
    val monitoringInterruptions = mutableListOf<String>()
    val updateAvailableShown = mutableListOf<String>()
    val updateClicked = mutableListOf<String>()

    override fun logAlarmToggled(enabled: Boolean) {
        alarmToggled += enabled
    }

    override fun logNotificationPermissionDenied() {
        notificationPermissionDeniedCount += 1
    }

    override fun logTestAlarmStarted() {
        testAlarmStartedCount += 1
    }

    override fun logTestAlarmFailed() {
        testAlarmFailedCount += 1
    }

    override fun logAlarmStarted(reason: String, hourOfDay: Int, alarmId: String?) {
        alarmStarted += reason to hourOfDay
    }

    override fun logAlarmStartBlocked(source: String, result: String, alarmId: String?) {
        alarmStartBlocked += source to result
    }

    override fun logAlarmStartFailed(source: String, reason: String, alarmId: String?) {
        alarmStartFailed += source to reason
    }

    override fun logAlarmStopped(reason: String, durationSec: Long?, alarmId: String?) {
        alarmStopped += reason to durationSec
    }

    override fun logBatteryLowReceived(alarmId: String, monitoringId: String, trigger: String) {
        batteryLowReceivedCount += 1
    }

    override fun logPowerConnectedReceived() {
        powerConnectedReceivedCount += 1
    }

    override fun logAlarmScreenForeground(reason: String) {
        alarmScreenForeground += reason
    }

    override fun logAlarmDismissRequested(source: String, alarmId: String?) {
        alarmDismissRequested += source
    }

    override fun logAlarmOutputResult(source: String, output: String, status: String, alarmId: String?) {
        alarmOutputResults += Triple(source, output, status)
    }

    override fun logMonitoringStateChanged(state: String) {
        monitoringStates += state
    }

    override fun logMonitoringLaunch(trigger: String, outcome: String, reason: String?, appVisibility: String, monitoringId: String?) {
        monitoringLaunches += Triple(trigger, outcome, reason)
        monitoringLaunchVisibilities += appVisibility
    }

    override fun logMonitoringDesiredActual(desired: Boolean, actual: String) {
        monitoringDesiredActual += desired to actual
    }

    override fun logMonitoringServiceLifecycle(event: String, appVisibility: String) {
        monitoringLifecycles += event to appVisibility
    }

    override fun logMonitoringInterruption(reason: String) {
        monitoringInterruptions += reason
    }

    override fun logUpdateAvailableShown(version: String) {
        updateAvailableShown += version
    }

    override fun logUpdateClicked(version: String) {
        updateClicked += version
    }
}
