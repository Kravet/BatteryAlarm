package com.example.batteryalarm.alarm

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.batteryalarm.R
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.lifecycle.AppActivityLifecycleTracker
import com.example.batteryalarm.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class BatteryLowMonitoringService : Service() {
    @Inject
    lateinit var batteryLowAlarmHandler: BatteryLowAlarmHandler

    @Inject
    lateinit var analytics: AppAnalytics

    @Inject
    lateinit var coordinator: AlarmSettingsCoordinator

    private val serviceId = UUID.randomUUID().toString()
    private var batteryEventReceiver: BroadcastReceiver? = null
    private var promotedToForeground = false
    private var monitoringActive = false

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service onCreate")
        analytics.recordSafely {
            logMonitoringServiceLifecycle(EVENT_CREATED, AppActivityLifecycleTracker.currentVisibility())
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand action=${intent?.action} startId=$startId")
        val attemptId = intent?.getStringExtra(EXTRA_ATTEMPT_ID)
        val appVisibility = AppActivityLifecycleTracker.currentVisibility()
        analytics.recordSafely {
            logMonitoringServiceLifecycle(
                if (intent == null) EVENT_NULL_INTENT_START else EVENT_START_COMMAND,
                appVisibility,
            )
        }
        try {
            if (!startMonitoring(appVisibility)) {
                analytics.recordSafely {
                    logMonitoringLaunch(
                        TRIGGER_SERVICE_PROMOTION,
                        OUTCOME_BLOCKED,
                        REASON_PROMOTION_DENIED,
                        appVisibility,
                    )
                }
                analytics.recordSafely { logMonitoringDesiredActual(desired = true, actual = ACTUAL_BLOCKED) }
                coordinator.onMonitoringPromotionResult(attemptId, serviceId, promoted = false)
                unregisterBatteryEventReceiver()
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            promotedToForeground = true
            coordinator.onMonitoringPromotionResult(attemptId, serviceId, promoted = true)
            Log.d(TAG, "Battery low monitoring started")
        } catch (exception: Exception) {
            analytics.recordSafely {
                logMonitoringLaunch(
                    TRIGGER_SERVICE_PROMOTION,
                    OUTCOME_FAILED,
                    boundedServiceFailure(exception),
                    appVisibility,
                )
            }
            analytics.recordSafely { logMonitoringDesiredActual(desired = true, actual = ACTUAL_FAILED) }
            analytics.recordSafely { logMonitoringStateChanged("initialization_failed") }
            coordinator.onMonitoringStartFailed(attemptId)
            throw exception
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "Service onDestroy")
        if (promotedToForeground) {
            promotedToForeground = false
            coordinator.onMonitoringServiceStopped(serviceId)
        }
        unregisterBatteryEventReceiver()
        analytics.recordSafely {
            logMonitoringServiceLifecycle(EVENT_DESTROYED, AppActivityLifecycleTracker.currentVisibility())
        }
        when (monitoringDesired) {
            false -> analytics.recordSafely {
                logMonitoringDesiredActual(desired = false, actual = ACTUAL_STOPPED)
            }
            true -> analytics.recordSafely {
                logMonitoringDesiredActual(desired = true, actual = if (monitoringActive) ACTUAL_INTERRUPTED else ACTUAL_FAILED)
            }
            null -> Unit
        }
        if (monitoringActive && monitoringDesired != false) {
            analytics.recordSafely { logMonitoringInterruption(REASON_SERVICE_DESTROYED) }
        }
        analytics.recordSafely { logMonitoringStateChanged("stopped") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        super.onDestroy()
    }

    private fun startMonitoring(appVisibility: String): Boolean {
        createChannelIfNeeded()
        val notification = buildMonitoringNotification()
        try {
            startForeground(NOTIFICATION_ID, notification)
        } catch (exception: IllegalStateException) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                exception !is ForegroundServiceStartNotAllowedException
            ) {
                throw exception
            }
            Log.w(TAG, "Foreground promotion denied; monitoring deferred until an eligible start", exception)
            analytics.recordSafely { logMonitoringStateChanged("promotion_deferred") }
            return false
        }
        registerBatteryEventReceiver()
        monitoringActive = true
        analytics.recordSafely { logMonitoringStateChanged("initialization_succeeded") }
        analytics.recordSafely {
            logMonitoringLaunch(TRIGGER_SERVICE_PROMOTION, OUTCOME_READY, null, appVisibility)
        }
        analytics.recordSafely { logMonitoringDesiredActual(desired = true, actual = ACTUAL_MONITORING) }
        return true
    }

    private fun buildMonitoringNotification() =
        alarmNotificationBuilder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.monitoring_notification_title))
            .setContentText(getString(R.string.monitoring_notification_body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    REQUEST_CONTENT,
                    MainActivity.createIntent(this),
                    pendingIntentFlags(),
                ),
            )
            .build()

    private fun registerBatteryEventReceiver() {
        if (batteryEventReceiver != null) {
            Log.d(TAG, "Battery event receiver already registered, skipping")
            return
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_BATTERY_LOW -> {
                        BatteryLowRecoveryCheckpoint.onSystemBatteryLow()
                        Log.d(TAG, "ACTION_BATTERY_LOW received")
                        analytics.recordSafely { logBatteryLowReceived() }
                        val pendingResult = goAsync()
                        batteryLowAlarmHandler.handleBatteryLow(context) {
                            pendingResult.finish()
                        }
                    }
                    Intent.ACTION_BATTERY_OKAY -> BatteryLowRecoveryCheckpoint.onBatteryOkayOrPlugged()
                    Intent.ACTION_POWER_CONNECTED -> {
                        BatteryLowRecoveryCheckpoint.onBatteryOkayOrPlugged()
                        Log.d(TAG, "ACTION_POWER_CONNECTED received")
                        analytics.recordSafely { logPowerConnectedReceived() }
                        val pendingResult = goAsync()
                        batteryLowAlarmHandler.handlePowerConnected {
                            pendingResult.finish()
                        }
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(Intent.ACTION_POWER_CONNECTED)
        }
        ContextCompat.registerReceiver(
            this,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        batteryEventReceiver = receiver
        Log.d(TAG, "Battery event receiver registered")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Give any already queued real battery broadcast a chance to claim the episode.
            mainExecutor.execute {
                if (batteryEventReceiver === receiver) {
                    checkForMissedBatteryLow()
                }
            }
        }
    }

    private fun checkForMissedBatteryLow() {
        val snapshot = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        if (!snapshot.hasExtra(BatteryManager.EXTRA_BATTERY_LOW)) return
        val plugType = snapshot.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        if (plugType < 0) return

        if (plugType != 0 || !snapshot.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)) {
            BatteryLowRecoveryCheckpoint.onBatteryOkayOrPlugged()
        } else if (BatteryLowRecoveryCheckpoint.claimMissedLow()) {
            Log.d(TAG, "Recovering a missed low-battery event")
            batteryLowAlarmHandler.handleBatteryLow(this) {}
        }
    }

    private fun unregisterBatteryEventReceiver() {
        val receiver = batteryEventReceiver ?: return
        unregisterReceiver(receiver)
        batteryEventReceiver = null
        Log.d(TAG, "Battery event receiver unregistered")
    }

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.monitoring_notification_title),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.monitoring_notification_body)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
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
        private const val TAG = "BatteryLowMonitoringSvc"
        const val ACTION_START = "com.example.batteryalarm.action.START_BATTERY_LOW_MONITORING"
        const val CHANNEL_ID = "battery_low_monitoring"
        const val NOTIFICATION_ID = 1002
        @Volatile
        var monitoringDesired: Boolean? = null
            internal set
        private const val EXTRA_ATTEMPT_ID = "com.example.batteryalarm.extra.MONITORING_ATTEMPT_ID"
        private const val REQUEST_CONTENT = 3001
        private const val EVENT_CREATED = "created"
        private const val EVENT_START_COMMAND = "start_command"
        private const val EVENT_NULL_INTENT_START = "null_intent_start"
        private const val EVENT_DESTROYED = "destroyed"
        private const val TRIGGER_SERVICE_PROMOTION = "service_promotion"
        private const val OUTCOME_BLOCKED = "blocked"
        private const val OUTCOME_FAILED = "failed"
        private const val OUTCOME_READY = "ready"
        private const val REASON_PROMOTION_DENIED = "foreground_promotion_denied"
        private const val REASON_SERVICE_DESTROYED = "service_destroyed"
        private const val ACTUAL_BLOCKED = "start_blocked"
        private const val ACTUAL_FAILED = "start_failed"
        private const val ACTUAL_MONITORING = "monitoring"
        private const val ACTUAL_STOPPED = "stopped"
        private const val ACTUAL_INTERRUPTED = "interrupted"

        fun startIntent(context: Context, attemptId: String): Intent =
            Intent(context, BatteryLowMonitoringService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ATTEMPT_ID, attemptId)
            }

        fun serviceIntent(context: Context): Intent =
            Intent(context, BatteryLowMonitoringService::class.java)
    }
}

private fun boundedServiceFailure(exception: Exception): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        exception is ForegroundServiceStartNotAllowedException
    ) {
        return "start_not_allowed"
    }
    return if (exception is SecurityException) "security_exception" else "service_initialization_exception"
}
