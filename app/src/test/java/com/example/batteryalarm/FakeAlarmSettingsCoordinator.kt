package com.example.batteryalarm

import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.MonitoringStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeAlarmSettingsCoordinator : AlarmSettingsCoordinator {
    private val status = MutableStateFlow(MonitoringStatus.Checking)
    override val monitoringStatus: StateFlow<MonitoringStatus> = status.asStateFlow()

    override fun start() = Unit
    override fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean) = Unit
    override fun onMonitoringStartFailed(attemptId: String?) = Unit
    override fun onMonitoringServiceStopped(serviceId: String) = Unit
    override fun retryDeferredStart() = Unit
}
