package com.example.batteryalarm.domain

import kotlinx.coroutines.flow.StateFlow

interface AlarmSettingsCoordinator {
    val monitoringStatus: StateFlow<MonitoringStatus>

    fun start()
    fun onMonitoringPromotionResult(promoted: Boolean)
    fun onMonitoringStartFailed()
    fun onMonitoringServiceStopped()
    fun retryDeferredStart()
}
