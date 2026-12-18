package com.example.batteryalarm.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.ui.AlarmActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class AlarmDismissReceiver : BroadcastReceiver() {
    @Inject
    lateinit var alarmController: AlarmController

    @Inject
    lateinit var analytics: AppAnalytics

    @Inject
    lateinit var alarmHandler: BatteryLowAlarmHandler

    override fun onReceive(context: Context, intent: Intent) {
        Log.d(TAG, "User dismissed alarm")
        val alarmId = intent.alarmId ?: return
        analytics.recordSafely { logAlarmDismissRequested(SOURCE_NOTIFICATION_ACTION, alarmId) }
        val result = alarmController.stopAlarm(AlarmStopReason.UserDismissed, alarmId)
        alarmHandler.recordDismissal(context, result, notificationId = alarmId)?.let { write ->
            val pending = goAsync()
            write.invokeOnCompletion { pending.finish() }
        }
        if (result is AlarmStopResult.Stopped) {
            context.startActivity(AlarmActivity.createFinishIntent(context))
        }
    }

    private companion object {
        const val TAG = "AlarmDismissReceiver"
        const val SOURCE_NOTIFICATION_ACTION = "notification_action"
    }
}
