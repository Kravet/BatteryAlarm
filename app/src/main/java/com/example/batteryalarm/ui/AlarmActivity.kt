package com.example.batteryalarm.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.example.batteryalarm.alarm.BatteryLowAlarmHandler
import com.example.batteryalarm.alarm.alarmId
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.recordSafely
import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.ui.theme.BatteryAlarmTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class AlarmActivity : ComponentActivity() {
    private val viewModel: AlarmViewModel by viewModels()
    private var displayedAlarmId by mutableStateOf<String?>(null)

    private val powerConnectedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_POWER_CONNECTED) return

            Log.d(TAG, "onReceive: finishing, reason=power_connected")
            finish()
        }
    }

    @Inject
    lateinit var analytics: AppAnalytics

    @Inject
    lateinit var alarmSettingsCoordinator: AlarmSettingsCoordinator

    @Inject
    lateinit var alarmHandler: BatteryLowAlarmHandler

    override fun onResume() {
        super.onResume()
        alarmSettingsCoordinator.retryDeferredStart()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            powerConnectedReceiver,
            IntentFilter(Intent.ACTION_POWER_CONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        finishIfNeeded("onStart")
    }

    override fun onStop() {
        unregisterReceiver(powerConnectedReceiver)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenFlags()

        if (finishIfNeeded("onCreate")) {
            return
        }
        displayedAlarmId = intent.alarmId ?: viewModel.activeAlarmId()

        Log.d(TAG, "onCreate: showing alarm overlay")
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isAppLaunchEntryPoint(intent)) {
                        finishAffinity()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            BatteryAlarmTheme {
                val alarmId = displayedAlarmId
                key(alarmId) {
                    LowBatteryAlarmScreen(
                        batteryPercentage = currentBatteryPercentage(),
                        onDismissAlarmClick = { dismissAlarmAndFinish(alarmId) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (shouldFinishImmediately(intent) && viewModel.isAlarmActive()) return
        if (intent.alarmId != null && intent.alarmId != viewModel.activeAlarmId()) return
        setIntent(intent)
        displayedAlarmId = intent.alarmId ?: viewModel.activeAlarmId()
        finishIfNeeded("onNewIntent")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return

        val reason = viewModel.activeAlarmStartReason()?.toAnalyticsValue() ?: return
        analytics.recordSafely { logAlarmScreenForeground(reason) }
    }

    private fun finishIfNeeded(source: String): Boolean {
        if (shouldFinishImmediately(intent)) {
            Log.d(TAG, "$source: finishing, reason=finish_action")
            finish()
            return true
        }

        if (!viewModel.isAlarmActive()) {
            Log.d(TAG, "$source: finishing, reason=alarm_inactive")
            finish()
            return true
        }

        return false
    }

    private fun dismissAlarmAndFinish(alarmId: String?) {
        analytics.recordSafely { logAlarmDismissRequested(SOURCE_SCREEN_HOLD, alarmId) }
        val result = viewModel.onDismissAlarmClick(alarmId)
        alarmHandler.recordDismissal(applicationContext, result)
        if (result == AlarmStopResult.Superseded) {
            displayedAlarmId = viewModel.activeAlarmId()
            return
        }
        if (isAppLaunchEntryPoint(intent)) {
            finishAffinity()
        } else {
            finish()
        }
    }

    private fun configureLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    private fun shouldFinishImmediately(intent: Intent?): Boolean =
        intent?.action == ACTION_FINISH

    private fun isAppLaunchEntryPoint(intent: Intent?): Boolean =
        intent?.getStringExtra(EXTRA_ENTRY_POINT) == ENTRY_POINT_APP_LAUNCH

    private fun AlarmStartReason.toAnalyticsValue(): String = when (this) {
        AlarmStartReason.SystemLowBattery -> "system_low_battery"
        AlarmStartReason.TestAlarmFlow -> "test"
    }

    private fun currentBatteryPercentage(): Int {
        val batteryManager = getSystemService(BatteryManager::class.java)
        val capacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity in 0..100) {
            return capacity
        }

        val batteryStatus = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            DEFAULT_BATTERY_PERCENTAGE
        }
    }

    companion object {
        private const val TAG = "AlarmActivity"
        private const val ACTION_FINISH = "com.example.batteryalarm.action.FINISH_ALARM"
        private const val DEFAULT_BATTERY_PERCENTAGE = 10
        private const val SOURCE_SCREEN_HOLD = "screen_hold"
        private const val EXTRA_ENTRY_POINT = "com.example.batteryalarm.extra.ALARM_ENTRY_POINT"
        private const val ENTRY_POINT_FULL_SCREEN = "full_screen"
        private const val ENTRY_POINT_APP_LAUNCH = "app_launch"

        fun createAlarmIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .putExtra(EXTRA_ENTRY_POINT, ENTRY_POINT_FULL_SCREEN)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )

        fun createAppLaunchAlarmIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .putExtra(EXTRA_ENTRY_POINT, ENTRY_POINT_APP_LAUNCH)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )

        fun createFinishIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .setAction(ACTION_FINISH)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
    }
}
