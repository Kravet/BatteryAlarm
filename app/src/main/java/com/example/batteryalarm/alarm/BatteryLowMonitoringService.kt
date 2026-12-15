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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.batteryalarm.R
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.recordSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.example.batteryalarm.domain.MonitoringStatus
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
    private val checkpoint by lazy { BatteryLowRecoveryCheckpoint.get(this) }
    private var receiverThread: HandlerThread? = null
    private var pendingSnapshot: Job? = null
    @Volatile private var batteryEventReceiver: BroadcastReceiver? = null
    @Volatile private var monitoringId = serviceId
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
        val launchId = attemptId ?: serviceId
        val trigger = if (intent == null) TRIGGER_STICKY_RESTART else TRIGGER_SERVICE_PROMOTION
        val appVisibility = AppActivityLifecycleTracker.currentVisibility()
        analytics.recordSafely {
            logMonitoringServiceLifecycle(
                if (intent == null) EVENT_NULL_INTENT_START else EVENT_START_COMMAND,
                appVisibility,
            )
        }
        try {
            monitoringId = launchId
            if (!startMonitoring()) {
                analytics.recordSafely {
                    logMonitoringLaunch(
                        trigger,
                        OUTCOME_BLOCKED,
                        REASON_PROMOTION_DENIED,
                        appVisibility,
                        launchId,
                    )
                }
                analytics.recordSafely { logMonitoringDesiredActual(desired = true, actual = ACTUAL_BLOCKED) }
                coordinator.onMonitoringPromotionResult(attemptId, serviceId, promoted = false)
                unregisterBatteryEventReceiver()
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            analytics.recordSafely { logMonitoringLaunch(trigger, OUTCOME_READY, null, appVisibility, launchId) }
            promotedToForeground = true
            coordinator.onMonitoringPromotionResult(attemptId, serviceId, promoted = true)
            Log.d(TAG, "Battery low monitoring started")
        } catch (exception: Exception) {
            analytics.recordSafely {
                logMonitoringLaunch(
                    trigger,
                    OUTCOME_FAILED,
                    boundedServiceFailure(exception),
                    appVisibility,
                    launchId,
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

    private fun startMonitoring(): Boolean {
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
                if (batteryEventReceiver !== this) return
                when (intent.action) {
                    Intent.ACTION_BATTERY_LOW -> {
                        val snapshot = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        if ((snapshot?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0) return
                        // LOW may arrive before the sticky BATTERY_CHANGED is updated.
                        // A known healthy snapshot gates replay, never a fresh system LOW.
                        val allowRecovery = Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                            snapshot?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, true) != false
                        val episode = checkpoint.beginLiveLow(allowRecovery) ?: return
                        Log.d(TAG, "ACTION_BATTERY_LOW received")
                        analytics.recordSafely { logBatteryLowReceived(episode, monitoringId, "system_broadcast") }
                        val pendingResult = goAsync()
                        batteryLowAlarmHandler.handleBatteryLow(context, episode) {
                            pendingResult.finish()
                        }
                    }
                    Intent.ACTION_BATTERY_OKAY -> checkpoint.onBatteryOkay()
                    Intent.ACTION_POWER_CONNECTED -> {
                        // Plugging in below the warning is not evidence that the low episode ended.
                        val snapshot = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                            snapshot?.hasExtra(BatteryManager.EXTRA_BATTERY_LOW) == true &&
                            !snapshot.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, true)
                        ) checkpoint.onBatteryOkay() else checkpoint.onPowerConnected()
                        Log.d(TAG, "ACTION_POWER_CONNECTED received")
                        analytics.recordSafely { logPowerConnectedReceived() }
                        val pendingResult = goAsync()
                        batteryLowAlarmHandler.handlePowerConnected {
                            pendingResult.finish()
                        }
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) checkForMissedBatteryLow()
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_OKAY)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        // Keep disk-backed episode transitions ordered with system broadcasts, off the main thread.
        val thread = HandlerThread("Battery events").apply { start() }
        receiverThread = thread
        val handler = Handler(thread.looper)
        batteryEventReceiver = receiver
        ContextCompat.registerReceiver(
            this,
            receiver,
            filter,
            null,
            handler,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        Log.d(TAG, "Battery event receiver registered")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // A sticky restart can register before DataStore restores the requested setting.
            pendingSnapshot = CoroutineScope(Dispatchers.Default).launch {
                coordinator.monitoringStatus.first { it == MonitoringStatus.Active }
                handler.post {
                    if (batteryEventReceiver === receiver) checkForMissedBatteryLow()
                }
            }
        }
    }

    private fun checkForMissedBatteryLow() {
        val snapshot = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        if (!snapshot.hasExtra(BatteryManager.EXTRA_BATTERY_LOW)) return
        val plugType = snapshot.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
        if (plugType < 0) return

        if (!snapshot.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)) {
            checkpoint.onBatteryOkay()
        } else if (plugType != 0) {
            checkpoint.onPowerConnected()
            Log.d(TAG, "Low-battery snapshot while plugged in")
        } else {
            val episode = checkpoint.beginSnapshotLow()
            if (episode == null) {
                Log.d(TAG, "Low-battery snapshot without new episode evidence")
                return
            }
            Log.d(TAG, "Delivering a low-battery episode from the current snapshot")
            analytics.recordSafely { logBatteryLowReceived(episode, monitoringId, "low_snapshot") }
            batteryLowAlarmHandler.handleBatteryLow(this, episode) {}
        }
    }

    private fun unregisterBatteryEventReceiver() {
        pendingSnapshot?.cancel()
        pendingSnapshot = null
        val receiver = batteryEventReceiver
        batteryEventReceiver = null
        if (receiver != null) unregisterReceiver(receiver)
        receiverThread?.quitSafely()
        receiverThread = null
        if (receiver == null) return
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
        private const val TRIGGER_STICKY_RESTART = "sticky_restart"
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
