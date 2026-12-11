package com.example.batteryalarm

import android.app.NotificationManager
import android.os.SystemClock
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.example.batteryalarm.alarm.AndroidAlarmNotifier
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Setup/cleanup helpers for the host-driven process-death E2E. The host script
 * completes instrumentation before it launches the normal app process to kill.
 */
@RunWith(AndroidJUnit4::class)
class ProcessDeathRecoveryE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Before
    fun requireHostHarness() {
        assumeTrue(
            "Run through .github/scripts/run-process-death-e2e.sh",
            InstrumentationRegistry.getArguments().getString(HOST_HARNESS_ARGUMENT) == "true",
        )
    }

    @Test
    fun persistEnabledMonitoringForHostRun() {
        clearAlarmNotification()
        val actions = createActions()
        actions.prepareCleanTestState(resetBattery = true)
        actions.establishDisabledBaseline()
        actions.enableBatteryAlarm()
        E2eAlarmLog.awaitMonitoringStarted(actions::runShell)
        actions.assertMonitoringServiceRunning()
        if (InstrumentationRegistry.getArguments().getString("episode") == "acknowledged") {
            val notifications = instrumentation.targetContext.getSystemService(NotificationManager::class.java)
            fun hasAlarm() = notifications.activeNotifications.any { it.id == AndroidAlarmNotifier.ALARM_NOTIFICATION_ID }
            actions.runShell("dumpsys battery set level 5")
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (!hasAlarm() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            check(hasAlarm()) { "No first alarm to acknowledge" }
            actions.dismissAlarmUiIfVisible()
            check(!hasAlarm()) { "First alarm was not acknowledged" }
        }
        actions.backgroundApp()
        Log.i(TAG, "SETUP_COMPLETE instrumentationPid=${Process.myPid()}")
    }

    @Test
    fun cleanupForHostDriver() {
        val actions = createActions()
        runCatching {
            actions.runShell("dumpsys battery reset")
            actions.dismissAlarmUiIfVisible()
            actions.launchApp()
            actions.disableBatteryAlarm()
            actions.runShell("dumpsys battery reset")
        }
        clearAlarmNotification()
        device.pressHome()
    }

    private fun clearAlarmNotification() {
        instrumentation.targetContext
            .getSystemService(NotificationManager::class.java)
            .cancel(AndroidAlarmNotifier.ALARM_NOTIFICATION_ID)
    }

    private fun createActions() = E2eTestActions(
        context = instrumentation.targetContext,
        device = device,
        instrumentation = instrumentation,
    )

    private companion object {
        const val TAG = "ProcessDeathRecoveryE2e"
        const val HOST_HARNESS_ARGUMENT = "processDeathHarness"
    }
}
