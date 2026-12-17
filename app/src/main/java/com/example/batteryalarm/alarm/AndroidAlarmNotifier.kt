package com.example.batteryalarm.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.compose.ui.graphics.toArgb
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.R
import com.example.batteryalarm.domain.AlarmNotifier
import com.example.batteryalarm.ui.theme.BrandRed
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.ui.AlarmActivity

class AndroidAlarmNotifier(
    private val context: Context,
    private val analytics: AppAnalytics,
) : AlarmNotifier {
    private val notificationManager =
        context.getSystemService(NotificationManager::class.java)

    override fun showAlarmStarted(reason: AlarmStartReason, alarmId: String?): Boolean {
        createChannelIfNeeded()
        if (!notificationManager.canPostAlarm()) {
            analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_NOTIFICATION, STATUS_BLOCKED, alarmId) }
            return false
        }

        val contentPendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CONTENT,
            AlarmActivity.createAppLaunchAlarmIntent(context).setAlarmIdentity(alarmId),
            pendingIntentFlags(),
        )

        val fullScreenIntent = AlarmActivity.createAlarmIntent(context).setAlarmIdentity(alarmId)
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_FULL_SCREEN,
            fullScreenIntent,
            pendingIntentFlags(),
        )

        val dismissIntent = Intent(context, AlarmDismissReceiver::class.java).setAlarmIdentity(alarmId)
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_DISMISS,
            dismissIntent,
            pendingIntentFlags(),
        )

        val notification = alarmNotificationBuilder(
            context,
            CHANNEL_ID,
            accentColor = BrandRed.toArgb(),
        )
            .setContentTitle(context.getString(R.string.alarm_notification_title))
            .setContentText(context.getString(R.string.alarm_notification_body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(false)
            .setAutoCancel(false)
            .setContentIntent(contentPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setDeleteIntent(dismissPendingIntent)
            .addAction(
                0,
                context.getString(R.string.dismiss),
                dismissPendingIntent,
            )
            .build()

        try {
            notificationManager.notify(ALARM_NOTIFICATION_ID, notification)
            analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_NOTIFICATION, STATUS_NOTIFY_RETURNED, alarmId) }
        } catch (exception: Exception) {
            analytics.recordSafely { logAlarmOutputResult(reason.analyticsValue(), OUTPUT_NOTIFICATION, STATUS_ERROR, alarmId) }
            throw exception
        }
        Log.d(TAG, "Posted alarm notification, reason=$reason")
        return true
    }

    override fun clearAlarm() {
        notificationManager.cancel(ALARM_NOTIFICATION_ID)
    }

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.alarm_notification_title),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.alarm_notification_body)
            setBypassDnd(true)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setSound(null, null)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun pendingIntentFlags(): Int {
        val immutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE
        } else {
            0
        }
        return PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag
    }

    companion object {
        private const val TAG = "AndroidAlarmNotifier"
        private const val OUTPUT_NOTIFICATION = "notification"
        private const val STATUS_NOTIFY_RETURNED = "notify_returned"
        private const val STATUS_BLOCKED = "blocked"
        private const val STATUS_ERROR = "error"
        const val CHANNEL_ID = "battery_alarm"
        const val ALARM_NOTIFICATION_ID = 1001

        private const val REQUEST_CONTENT = 2000
        private const val REQUEST_FULL_SCREEN = 2001
        private const val REQUEST_DISMISS = 2002
    }
}

internal val Intent.alarmId: String?
    get() = data?.takeIf { it.scheme == "battery-alarm" }?.schemeSpecificPart

internal fun NotificationManager.canPostAlarm(): Boolean =
    areNotificationsEnabled() && (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        getNotificationChannel(AndroidAlarmNotifier.CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE)

internal fun Intent.setAlarmIdentity(alarmId: String?): Intent =
    if (alarmId == null) this else setData(Uri.fromParts("battery-alarm", alarmId, null))

private fun AlarmStartReason.analyticsValue(): String = when (this) {
    AlarmStartReason.SystemLowBattery -> "system_low_battery"
    AlarmStartReason.TestAlarmFlow -> "test"
}
