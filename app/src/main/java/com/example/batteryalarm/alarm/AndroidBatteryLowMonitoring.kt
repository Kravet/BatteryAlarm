package com.example.batteryalarm.alarm

import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.AppErrorReporter
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.analytics.recordSafely as recordErrorSafely
import com.example.batteryalarm.domain.BatteryLowMonitoring
import com.example.batteryalarm.lifecycle.AppActivityLifecycleTracker
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidBatteryLowMonitoring @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val analytics: AppAnalytics,
    private val errorReporter: AppErrorReporter,
) : BatteryLowMonitoring {
    override fun setEnabled(enabled: Boolean, attemptId: String?): Boolean {
        BatteryLowRecoveryCheckpoint.get(appContext).setMonitoringRequested(enabled)
        BatteryLowMonitoringService.monitoringDesired = enabled
        Log.d(TAG, "Battery low monitoring enabled=$enabled")
        analytics.recordSafely {
            logMonitoringDesiredActual(
                desired = enabled,
                actual = if (enabled) ACTUAL_START_REQUESTED else ACTUAL_STOP_REQUESTED,
            )
        }
        if (enabled) {
            Log.d(TAG, "Requesting foreground monitoring service start")
            val appVisibility = AppActivityLifecycleTracker.currentVisibility()
            try {
                ContextCompat.startForegroundService(
                    appContext,
                    BatteryLowMonitoringService.startIntent(appContext, requireNotNull(attemptId)),
                )
                analytics.recordSafely {
                    logMonitoringLaunch(TRIGGER_SETTINGS, OUTCOME_REQUESTED, null, appVisibility, attemptId)
                }
            } catch (exception: Exception) {
                analytics.recordSafely {
                    logMonitoringLaunch(
                        TRIGGER_SETTINGS,
                        OUTCOME_FAILED,
                        boundedStartFailure(exception),
                        appVisibility,
                        attemptId,
                    )
                }
                analytics.recordSafely { logMonitoringDesiredActual(desired = true, actual = ACTUAL_FAILED) }
                analytics.recordSafely { logMonitoringStateChanged("initialization_failed") }
                errorReporter.recordErrorSafely("monitoring_service_request", exception)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    exception is ForegroundServiceStartNotAllowedException
                ) {
                    Log.w(TAG, "Monitoring start deferred until activity resumes", exception)
                    return false
                }
                throw exception
            }
        } else {
            Log.d(TAG, "Requesting foreground monitoring service stop")
            appContext.stopService(BatteryLowMonitoringService.serviceIntent(appContext))
        }
        return true
    }

    override fun onStickyMonitoringReconciled() {
        BatteryLowRecoveryCheckpoint.get(appContext).setMonitoringRequested(true)
        BatteryLowMonitoringService.monitoringDesired = true
    }

    private companion object {
        const val TAG = "BatteryLowMonitoring"
        const val TRIGGER_SETTINGS = "coordinator_request"
        const val OUTCOME_REQUESTED = "requested"
        const val OUTCOME_FAILED = "failed"
        const val ACTUAL_START_REQUESTED = "start_requested"
        const val ACTUAL_STOP_REQUESTED = "stop_requested"
        const val ACTUAL_FAILED = "start_failed"
    }
}

private fun boundedStartFailure(exception: Exception): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        exception is android.app.ForegroundServiceStartNotAllowedException
    ) {
        return "start_not_allowed"
    }
    return if (exception is SecurityException) "security_exception" else "start_exception"
}
