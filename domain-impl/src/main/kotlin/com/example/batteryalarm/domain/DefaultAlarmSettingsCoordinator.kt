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
    private var startInFlight = false
    private var retryInFlight = false
    private var foregroundRetryPending = false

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
        if (!monitoringRequested || !startInFlight) return

        val wasRetry = retryInFlight
        startInFlight = false
        startDeferred = !promoted
        if (promoted) {
            retryInFlight = false
            foregroundRetryPending = false
        } else {
            retryInFlight = false
        }
        if (!promoted && !wasRetry && foregroundRetryPending) {
            foregroundRetryPending = false
            retryInFlight = true
            syncAlarmSetting(true)
        }
    }

    @Synchronized
    override fun retryDeferredStart() {
        if (!monitoringRequested) return

        if (startInFlight) {
            if (!retryInFlight) foregroundRetryPending = true
        } else if (startDeferred) {
            foregroundRetryPending = false
            retryInFlight = true
            syncAlarmSetting(true)
        }
    }

    @Synchronized
    private fun syncAlarmSetting(enabled: Boolean) {
        monitoringRequested = enabled
        if (!enabled) {
            startInFlight = false
            startDeferred = false
            retryInFlight = false
            foregroundRetryPending = false
            batteryLowMonitoring.setEnabled(false)
            alarmController.stopAlarm(AlarmStopReason.SettingsDisabled)
            return
        }

        startInFlight = true
        startDeferred = false
        val applied = batteryLowMonitoring.setEnabled(true)
        if (!applied) {
            startInFlight = false
            startDeferred = true
            retryInFlight = false
        }
    }
}
