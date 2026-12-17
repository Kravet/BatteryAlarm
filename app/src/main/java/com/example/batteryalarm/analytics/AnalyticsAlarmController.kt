package com.example.batteryalarm.analytics

import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmStartOutcome
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStartResult
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import kotlinx.coroutines.CancellationException
import java.util.Calendar
import java.util.UUID

class AnalyticsAlarmController(
    private val delegate: AlarmController,
    private val analytics: AppAnalytics,
    private val errorReporter: AppErrorReporter,
) : AlarmController {
    override val state: AlarmState
        get() = delegate.state

    override suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult =
        startAlarm(reason, UUID.randomUUID().toString())

    override suspend fun startAlarm(reason: AlarmStartReason, alarmId: String): AlarmStartResult =
        startAlarmWithOutcome(reason, alarmId).result.getOrThrow()

    override suspend fun startAlarmWithOutcome(reason: AlarmStartReason, alarmId: String): AlarmStartOutcome {
        val outcome = try {
            delegate.startAlarmWithOutcome(reason, alarmId)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            recordStartFailure(reason, alarmId, exception)
            throw exception
        }
        outcome.replacedAlarm?.let { previous ->
            analytics.recordSafely {
                logAlarmStopped(
                    AlarmStopReason.ReplacedByRealAlarm.toAnalyticsValue(),
                    durationSec = null,
                    previous.alarmId,
                )
            }
        }
        val failure = outcome.result.exceptionOrNull()
        if (failure != null) {
            if (failure is CancellationException) throw failure
            if (failure !is Exception) throw failure
            recordStartFailure(reason, alarmId, failure)
            return outcome
        }
        when (outcome.result.getOrThrow()) {
            is AlarmStartResult.Started -> {
                val hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                analytics.recordSafely { logAlarmStarted(reason.toAnalyticsValue(), hourOfDay, alarmId) }
            }
            is AlarmStartResult.AlreadyActive -> {
                analytics.recordSafely { logAlarmStartBlocked(reason.toAnalyticsValue(), RESULT_ALREADY_ACTIVE, alarmId) }
            }
            AlarmStartResult.Disabled -> {
                analytics.recordSafely { logAlarmStartBlocked(reason.toAnalyticsValue(), RESULT_DISABLED, alarmId) }
            }
            AlarmStartResult.Superseded -> {
                analytics.recordSafely { logAlarmStartBlocked(reason.toAnalyticsValue(), RESULT_SUPERSEDED, alarmId) }
            }
        }
        return outcome
    }

    private fun recordStartFailure(reason: AlarmStartReason, alarmId: String, exception: Exception) {
        analytics.recordSafely {
            logAlarmStartFailed(reason.toAnalyticsValue(), REASON_START_EXCEPTION, alarmId)
        }
        errorReporter.recordSafely("alarm_start", exception)
    }

    override fun stopAlarm(reason: AlarmStopReason): AlarmStopResult = stop(reason, null)

    override fun stopAlarm(reason: AlarmStopReason, expectedAlarmId: String): AlarmStopResult =
        stop(reason, expectedAlarmId)

    private fun stop(reason: AlarmStopReason, expectedAlarmId: String?): AlarmStopResult {
        val result = try {
            if (expectedAlarmId == null) delegate.stopAlarm(reason) else delegate.stopAlarm(reason, expectedAlarmId)
        } catch (exception: Exception) {
            errorReporter.recordSafely("alarm_stop", exception)
            throw exception
        }
        if (result is AlarmStopResult.Stopped) {
            analytics.recordSafely {
                logAlarmStopped(reason.toAnalyticsValue(), durationSec = null, result.previousState.alarmId)
            }
        }
        return result
    }

    private fun AlarmStartReason.toAnalyticsValue(): String = when (this) {
        AlarmStartReason.SystemLowBattery -> "system_low_battery"
        AlarmStartReason.TestAlarmFlow -> "test"
    }

    private fun AlarmStopReason.toAnalyticsValue(): String = when (this) {
        AlarmStopReason.PowerConnected -> "power_connected"
        AlarmStopReason.SettingsDisabled -> "settings_disabled"
        AlarmStopReason.UserDismissed -> "user_dismissed"
        AlarmStopReason.ReplacedByRealAlarm -> "replaced_by_real_alarm"
    }

    private companion object {
        const val RESULT_ALREADY_ACTIVE = "already_active"
        const val RESULT_DISABLED = "disabled"
        const val RESULT_SUPERSEDED = "superseded"
        const val REASON_START_EXCEPTION = "start_exception"
    }
}
