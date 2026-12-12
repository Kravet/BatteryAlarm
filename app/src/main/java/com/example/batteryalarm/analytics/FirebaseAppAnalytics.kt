package com.example.batteryalarm.analytics

import android.os.Bundle
import com.google.firebase.analytics.FirebaseAnalytics
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseAppAnalytics @Inject constructor(
    private val firebaseAnalytics: FirebaseAnalytics,
) : AppAnalytics {
    @Volatile
    private var alarmStartedAtEpochMs: Long? = null

    override fun logAlarmToggled(enabled: Boolean) {
        log(EVENT_ALARM_TOGGLED) {
            putBoolean(PARAM_ENABLED, enabled)
        }
    }

    override fun logNotificationPermissionDenied() {
        log(EVENT_NOTIFICATION_PERMISSION_DENIED)
    }

    override fun logTestAlarmStarted() {
        log(EVENT_TEST_ALARM_STARTED)
    }

    override fun logTestAlarmFailed() {
        log(EVENT_TEST_ALARM_FAILED)
    }

    override fun logAlarmStarted(reason: String, hourOfDay: Int, alarmId: String?) {
        alarmStartedAtEpochMs = System.currentTimeMillis()
        log(EVENT_ALARM_STARTED) {
            alarmId?.let { putString("alarm_id", it) }
            putString(PARAM_REASON, reason)
            putLong(PARAM_HOUR_OF_DAY, hourOfDay.toLong())
        }
    }

    override fun logAlarmStartBlocked(source: String, result: String, alarmId: String?) {
        log(EVENT_ALARM_START_BLOCKED) {
            alarmId?.let { putString("alarm_id", it) }
            putString(PARAM_SOURCE, source)
            putString(PARAM_RESULT, result)
        }
    }

    override fun logAlarmStartFailed(source: String, reason: String, alarmId: String?) {
        log(EVENT_ALARM_START_FAILED) {
            alarmId?.let { putString("alarm_id", it) }
            putString(PARAM_SOURCE, source)
            putString(PARAM_REASON, reason)
        }
    }

    override fun logAlarmStopped(reason: String, durationSec: Long?, alarmId: String?) {
        val startedAt = alarmStartedAtEpochMs
        alarmStartedAtEpochMs = null
        val resolvedDurationSec = durationSec
            ?: startedAt?.let { ((System.currentTimeMillis() - it) / 1000L).coerceAtLeast(0L) }
        log(EVENT_ALARM_STOPPED) {
            alarmId?.let { putString("alarm_id", it) }
            putString(PARAM_REASON, reason)
            if (resolvedDurationSec != null) {
                putLong(PARAM_DURATION_SEC, resolvedDurationSec)
            }
        }
    }

    override fun logBatteryLowReceived(alarmId: String, monitoringId: String, trigger: String) {
        log(EVENT_BATTERY_LOW_RECEIVED) {
            putString("alarm_id", alarmId)
            putString("monitoring_id", monitoringId)
            putString("trigger", trigger)
        }
    }

    override fun logPowerConnectedReceived() {
        log(EVENT_POWER_CONNECTED_RECEIVED)
    }

    override fun logAlarmScreenForeground(reason: String) {
        log(EVENT_ALARM_SCREEN_FOREGROUND) {
            putString(PARAM_REASON, reason)
        }
    }

    override fun logAlarmDismissRequested(source: String, alarmId: String?) {
        log(EVENT_ALARM_DISMISS_REQUESTED) {
            alarmId?.let { putString("alarm_id", it) }
            putString(PARAM_SOURCE, source)
        }
    }

    override fun logAlarmOutputResult(source: String, output: String, status: String, alarmId: String?) {
        emit(AlarmDiagnosticEventBuilder.outputResult(source, output, status, alarmId))
    }

    override fun logMonitoringStateChanged(state: String) {
        log(EVENT_MONITORING_STATE_CHANGED) {
            putString(PARAM_STATE, state)
        }
    }

    override fun logMonitoringLaunch(trigger: String, outcome: String, reason: String?, appVisibility: String, monitoringId: String?) {
        emit(AlarmDiagnosticEventBuilder.monitoringLaunch(trigger, outcome, reason, appVisibility, monitoringId))
    }

    override fun logMonitoringDesiredActual(desired: Boolean, actual: String) {
        emit(AlarmDiagnosticEventBuilder.monitoringDesiredActual(desired, actual))
    }

    override fun logMonitoringServiceLifecycle(event: String, appVisibility: String) {
        emit(AlarmDiagnosticEventBuilder.monitoringLifecycle(event, appVisibility))
    }

    override fun logMonitoringInterruption(reason: String) {
        emit(AlarmDiagnosticEventBuilder.monitoringInterruption(reason))
    }

    override fun logUpdateAvailableShown(version: String) {
        log(EVENT_UPDATE_AVAILABLE_SHOWN) {
            putString(PARAM_VERSION, version)
        }
    }

    override fun logUpdateClicked(version: String) {
        log(EVENT_UPDATE_CLICKED) {
            putString(PARAM_VERSION, version)
        }
    }

    private inline fun log(name: String, buildParams: Bundle.() -> Unit = {}) {
        val params = Bundle().apply(buildParams)
        firebaseAnalytics.logEvent(name, params.takeUnless { it.isEmpty })
    }

    private fun emit(event: AlarmDiagnosticEvent) {
        val params = Bundle().apply {
            event.parameters.forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    else -> putString(key, value.toString())
                }
            }
        }
        firebaseAnalytics.logEvent(event.name, params.takeUnless { it.isEmpty })
    }

    private companion object {
        const val EVENT_ALARM_TOGGLED = "alarm_toggled"
        const val EVENT_NOTIFICATION_PERMISSION_DENIED = "notification_permission_denied"
        const val EVENT_TEST_ALARM_STARTED = "test_alarm_started"
        const val EVENT_TEST_ALARM_FAILED = "test_alarm_failed"
        const val EVENT_ALARM_STARTED = "alarm_started"
        const val EVENT_ALARM_START_BLOCKED = "alarm_start_blocked"
        const val EVENT_ALARM_START_FAILED = "alarm_start_failed"
        const val EVENT_ALARM_STOPPED = "alarm_stopped"
        const val EVENT_BATTERY_LOW_RECEIVED = "battery_low_received"
        const val EVENT_POWER_CONNECTED_RECEIVED = "power_connected_received"
        const val EVENT_ALARM_SCREEN_FOREGROUND = "alarm_screen_foreground"
        const val EVENT_ALARM_DISMISS_REQUESTED = "alarm_dismiss_requested"
        const val EVENT_MONITORING_STATE_CHANGED = "monitoring_state_changed"
        const val EVENT_UPDATE_AVAILABLE_SHOWN = "update_available_shown"
        const val EVENT_UPDATE_CLICKED = "update_clicked"

        const val PARAM_ENABLED = "enabled"
        const val PARAM_REASON = "reason"
        const val PARAM_RESULT = "result"
        const val PARAM_HOUR_OF_DAY = "hour_of_day"
        const val PARAM_DURATION_SEC = "duration_sec"
        const val PARAM_VERSION = "version"
        const val PARAM_SOURCE = "source"
        const val PARAM_STATE = "state"
    }
}
