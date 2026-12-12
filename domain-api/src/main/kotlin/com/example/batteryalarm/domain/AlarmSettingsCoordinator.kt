package com.example.batteryalarm.domain

import kotlinx.coroutines.flow.StateFlow

interface AlarmSettingsCoordinator {
    val monitoringStatus: StateFlow<MonitoringStatus>

    fun start()
    /** A null [attemptId] represents a framework sticky restart, not an app request. */
    fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean)
    fun onMonitoringStartFailed(attemptId: String?)
    fun onMonitoringServiceStopped(serviceId: String)
    fun retryDeferredStart()
}
