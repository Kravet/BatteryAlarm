package com.example.batteryalarm.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal class DefaultAlarmSettingsCoordinator(
    private val alarmSettingsRepository: AlarmSettingsRepository,
    private val batteryLowMonitoring: BatteryLowMonitoring,
    private val alarmController: AlarmController,
    private val scope: CoroutineScope,
) : AlarmSettingsCoordinator {
    private var started = false
    private var monitoringRequested = false
    private var startDeferred = false

    @Synchronized
    override fun start() {
        if (started) {
            return
        }
        started = true

        scope.launch {
            alarmSettingsRepository.alarmEnabled
                .distinctUntilChanged()
                .catch { exception ->
                    if (exception is CancellationException) {
                        throw exception
                    }
                }
                .collect { enabled ->
                    syncAlarmSetting(enabled)
                }
        }
    }

    @Synchronized
    override fun onMonitoringPromotionResult(promoted: Boolean) {
        startDeferred = monitoringRequested && !promoted
    }

    @Synchronized
    override fun retryDeferredStart() {
        if (startDeferred) syncAlarmSetting(true)
    }

    @Synchronized
    private fun syncAlarmSetting(enabled: Boolean) {
        monitoringRequested = enabled
        val applied = batteryLowMonitoring.setEnabled(enabled)
        startDeferred = enabled && !applied
        if (!enabled) {
            alarmController.stopAlarm(AlarmStopReason.SettingsDisabled)
        }
    }
}
