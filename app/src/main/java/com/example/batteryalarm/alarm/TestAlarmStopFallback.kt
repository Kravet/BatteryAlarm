package com.example.batteryalarm.alarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.MonitoringStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.mapNotNull

/** Test playback can outlive the screen and does not require the monitoring service. */
@Singleton
class TestAlarmStopFallback @Inject constructor(
    @param:ApplicationContext private val app: Context,
    private val controller: AlarmController,
    private val coordinator: AlarmSettingsCoordinator,
    handler: BatteryLowAlarmHandler,
) : BroadcastReceiver() {
    private var registered = false

    // Register once on first use, not at every launch. The app-context receiver cannot
    // wake a dead process and holds neither an Activity nor a foreground service.
    @MainThread
    fun watchPower() {
        if (registered) return
        ContextCompat.registerReceiver(
            app,
            this,
            IntentFilter(Intent.ACTION_POWER_CONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        registered = true
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_POWER_CONNECTED) return
        try {
            controller.stopUnmonitoredTest(coordinator.monitoringStatus.value)
        } catch (e: Exception) {
            Log.e("TestAlarmStopFallback", "Failed to stop test playback", e)
        }
    }

    // Replay on resume, but never reopen a stopped or superseded test.
    internal val stopScreenRequests = handler.lastStartedTestId.mapNotNull { id ->
        if (id == null || id != controller.state.testId()) return@mapNotNull null
        id.takeUnless { app.getSystemService(NotificationManager::class.java).canPostAlarm() }
    }
}

internal fun AlarmState.testId(): String? =
    (this as? AlarmState.Active)?.takeIf { it.startReason == AlarmStartReason.TestAlarmFlow }?.alarmId

internal fun AlarmController.stopUnmonitoredTest(status: MonitoringStatus) {
    // The active service owns ordered charging vs. LOW delivery. Never issue an
    // unscoped stop: a real LOW can replace a test between reading state and stopping.
    if (status == MonitoringStatus.Active) return
    val id = state.testId() ?: return
    stopAlarm(AlarmStopReason.PowerConnected, id)
}
