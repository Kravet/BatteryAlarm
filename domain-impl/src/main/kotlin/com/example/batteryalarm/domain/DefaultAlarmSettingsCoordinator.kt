package com.example.batteryalarm.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal class DefaultAlarmSettingsCoordinator(
    private val alarmSettingsRepository: AlarmSettingsRepository,
    private val batteryLowMonitoring: BatteryLowMonitoring,
    private val alarmController: AlarmController,
    private val scope: CoroutineScope,
) : AlarmSettingsCoordinator {
    private val _monitoringStatus = MutableStateFlow(MonitoringStatus.Checking)
    override val monitoringStatus: StateFlow<MonitoringStatus> = _monitoringStatus.asStateFlow()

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

        if (!promoted) {
            deferCurrentStart()
            return
        }

        startInFlight = false
        startDeferred = false
        _monitoringStatus.value = MonitoringStatus.Active
        retryInFlight = false
        foregroundRetryPending = false
    }

    @Synchronized
    override fun onMonitoringStartFailed() {
        if (!monitoringRequested || !startInFlight) return
        deferCurrentStart()
    }

    private fun deferCurrentStart() {
        val wasRetry = retryInFlight
        startInFlight = false
        startDeferred = true
        _monitoringStatus.value = MonitoringStatus.Deferred
        retryInFlight = false
        if (!wasRetry && foregroundRetryPending) {
            foregroundRetryPending = false
            retryInFlight = true
            syncAlarmSetting(true)
        }
    }

    @Synchronized
    override fun onMonitoringServiceStopped() {
        if (!monitoringRequested) {
            _monitoringStatus.value = MonitoringStatus.Disabled
            return
        }
        if (startInFlight) return

        startInFlight = false
        startDeferred = true
        _monitoringStatus.value = MonitoringStatus.Deferred
        if (foregroundRetryPending && !retryInFlight) {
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
            _monitoringStatus.value = MonitoringStatus.Disabled
            batteryLowMonitoring.setEnabled(false)
            alarmController.stopAlarm(AlarmStopReason.SettingsDisabled)
            return
        }

        startInFlight = true
        startDeferred = false
        _monitoringStatus.value = MonitoringStatus.Starting
        val applied = batteryLowMonitoring.setEnabled(true)
        if (!applied) {
            startInFlight = false
            startDeferred = true
            retryInFlight = false
            _monitoringStatus.value = MonitoringStatus.Deferred
        }
    }
}
