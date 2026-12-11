package com.example.batteryalarm.alarm

/**
 * Remembers a known non-alarming state across service instances in this process only.
 * A low broadcast consumes that checkpoint even if the user later dismisses the alarm.
 * With no checkpoint (for example after process death), we must not replay a possibly
 * acknowledged low-battery episode from the current snapshot alone.
 */
internal object BatteryLowRecoveryCheckpoint {
    private var monitoringRequested = false
    private var armed = false

    @Synchronized
    fun setMonitoringRequested(requested: Boolean) {
        monitoringRequested = requested
        if (!requested) armed = false
    }

    @Synchronized
    fun onBatteryOkayOrPlugged() {
        armed = monitoringRequested
    }

    @Synchronized
    fun onSystemBatteryLow() {
        armed = false
    }

    @Synchronized
    fun claimMissedLow(): Boolean {
        if (!monitoringRequested || !armed) return false
        armed = false
        return true
    }
}
