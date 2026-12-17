package com.example.batteryalarm

import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.MonitoringStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class FakeAlarmSettingsCoordinator(
    preferences: Flow<Boolean>,
    scope: CoroutineScope,
) : AlarmSettingsCoordinator {
    override val protectionEnabled: StateFlow<Boolean?> =
        preferences.stateIn(scope, SharingStarted.Eagerly, initialValue = null)
    private val status = MutableStateFlow(MonitoringStatus.Checking)
    override val monitoringStatus: StateFlow<MonitoringStatus> = status.asStateFlow()

    override fun start() = Unit
    override fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean) = Unit
    override fun onMonitoringStartFailed(attemptId: String?) = Unit
    override fun onMonitoringServiceStopped(serviceId: String) = Unit
    override fun retryDeferredStart() = Unit
}
