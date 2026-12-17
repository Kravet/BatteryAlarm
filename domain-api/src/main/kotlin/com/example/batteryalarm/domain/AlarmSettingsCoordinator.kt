package com.example.batteryalarm.domain

import kotlinx.coroutines.flow.StateFlow

interface AlarmSettingsCoordinator {
    /** Latest confirmed persisted preference, or null until the read succeeds. */
    val protectionEnabled: StateFlow<Boolean?>
    val monitoringStatus: StateFlow<MonitoringStatus>

    fun start()
    /** A null [attemptId] represents a framework sticky restart, not an app request. */
    fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean)
    fun onMonitoringStartFailed(attemptId: String?)
    fun onMonitoringServiceStopped(serviceId: String)
    fun retryDeferredStart()
}
