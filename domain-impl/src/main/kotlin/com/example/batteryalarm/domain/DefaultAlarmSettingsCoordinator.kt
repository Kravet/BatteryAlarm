package com.example.batteryalarm.domain

import java.util.UUID
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

internal class DefaultAlarmSettingsCoordinator(
    private val alarmSettingsRepository: AlarmSettingsRepository,
    private val batteryLowMonitoring: BatteryLowMonitoring,
    private val alarmController: AlarmController,
    private val scope: CoroutineScope,
) : AlarmSettingsCoordinator {
    private val _protectionEnabled = MutableStateFlow<Boolean?>(null)
    override val protectionEnabled: StateFlow<Boolean?> = _protectionEnabled.asStateFlow()

    private val _monitoringStatus = MutableStateFlow(MonitoringStatus.Checking)
    override val monitoringStatus: StateFlow<MonitoringStatus> = _monitoringStatus.asStateFlow()

    private var started = false
    private var settingsObserved = false
    private var monitoringRequested = false
    private var startDeferred = false
    private var pendingAttemptId: String? = null
    private var activeServiceId: String? = null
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
                .retryWhen { exception, attempt ->
                    if (exception is CancellationException) return@retryWhen false
                    _protectionEnabled.value = null
                    if (exception !is IOException || attempt > 0) return@retryWhen false
                    delay(1_000L)
                    true
                }
                .catch { exception ->
                    if (exception is CancellationException) {
                        throw exception
                    }
                    onSettingsReadFailed()
                }
                .collect { enabled ->
                    _protectionEnabled.value = enabled
                    syncAlarmSetting(enabled)
                }
        }
    }

    @Synchronized
    private fun onSettingsReadFailed() {
        started = false
        if (activeServiceId == null) _monitoringStatus.value = MonitoringStatus.Deferred
    }

    @Synchronized
    override fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean) {
        if (attemptId == null) {
            // A sticky restart must not resolve an explicit request or replace its active service.
            if (promoted && pendingAttemptId == null && activeServiceId == null &&
                (!settingsObserved || monitoringRequested)
            ) {
                activeServiceId = serviceId
                if (monitoringRequested) markActive()
            }
            return
        }

        if (attemptId != pendingAttemptId) return
        if (!promoted) {
            deferCurrentStart()
            return
        }

        activeServiceId = serviceId
        markActive()
    }

    private fun markActive() {
        pendingAttemptId = null
        startDeferred = false
        _monitoringStatus.value = MonitoringStatus.Active
        retryInFlight = false
        foregroundRetryPending = false
    }

    @Synchronized
    override fun onMonitoringStartFailed(attemptId: String?) {
        if (attemptId == null || attemptId != pendingAttemptId) return
        deferCurrentStart()
    }

    private fun deferCurrentStart() {
        val wasRetry = retryInFlight
        pendingAttemptId = null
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
    override fun onMonitoringServiceStopped(serviceId: String) {
        if (serviceId != activeServiceId) return

        activeServiceId = null
        if (!monitoringRequested || pendingAttemptId != null) return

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
        if (!started) {
            start()
            return
        }
        if (!monitoringRequested) return

        if (pendingAttemptId != null) {
            if (!retryInFlight) foregroundRetryPending = true
        } else if (startDeferred) {
            foregroundRetryPending = false
            retryInFlight = true
            syncAlarmSetting(true)
        }
    }

    @Synchronized
    private fun syncAlarmSetting(enabled: Boolean) {
        settingsObserved = true
        monitoringRequested = enabled
        if (!enabled) {
            pendingAttemptId = null
            activeServiceId = null
            startDeferred = false
            retryInFlight = false
            foregroundRetryPending = false
            _monitoringStatus.value = MonitoringStatus.Disabled
            batteryLowMonitoring.setEnabled(false, attemptId = null)
            alarmController.stopAlarm(AlarmStopReason.SettingsDisabled)
            return
        }

        // The framework can restart the service before DataStore emits its first value.
        if (activeServiceId != null) {
            batteryLowMonitoring.onStickyMonitoringReconciled()
            markActive()
            return
        }

        val attemptId = UUID.randomUUID().toString()
        pendingAttemptId = attemptId
        startDeferred = false
        _monitoringStatus.value = MonitoringStatus.Starting
        val applied = batteryLowMonitoring.setEnabled(true, attemptId)
        if (!applied) {
            pendingAttemptId = null
            startDeferred = true
            retryInFlight = false
            _monitoringStatus.value = MonitoringStatus.Deferred
        }
    }
}
