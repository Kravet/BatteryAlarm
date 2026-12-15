package com.example.batteryalarm

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.batteryalarm.alarm.AndroidAlarmNotifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run one method per host invocation with POST_NOTIFICATIONS revoked beforehand.
 * Revoking it inside instrumentation would kill the very process under test.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class DeniedTestAlarmE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val actions = E2eTestActions(context, device, instrumentation)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val hostRun = InstrumentationRegistry.getArguments().getString("deniedAlarmHarness") == "true"

    @Before fun startWithProtectionOffAndNotificationPermissionDenied() {
        assumeTrue("Requires isolated host permission setup", hostRun)
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        assertFalse(notifications.areNotificationsEnabled())
        actions.wakeAndUnlock()
        actions.resetBatteryState()
        actions.launchApp()
        actions.disableBatteryAlarmFromMainScreen()
        actions.assertAlarmEnabledConsistent(expectedEnabled = false)
        assertEquals(0, plugged())
        assertFalse("Expected silence before the test", isPlaying())
        actions.tapTestAlarmButton()
    }

    private fun assertTestPlaying() {
        await("Test never started Android alarm audio") { isPlaying() }
        actions.assertMonitoringServiceNotRunning()
        assertFalse(notifications.activeNotifications.any { it.id == AndroidAlarmNotifier.ALARM_NOTIFICATION_ID })
    }

    @Test fun chargerStopsBackgroundTestWithoutReopeningApp() {
        assertTestPlaying()
        actions.backgroundApp()
        actions.assertAppNotInForeground()
        assertTrue("Test no longer playing before charger connection", isPlaying())
        actions.runShell("dumpsys battery set -f ac 1")
        await("AC connection not observed") { plugged() == BatteryManager.BATTERY_PLUGGED_AC }
        await("Test alarm audio still playing after AC connection with monitoring OFF") { !isPlaying() }
        actions.assertAppNotInForeground()
        actions.assertMonitoringServiceNotRunning()
    }

    @Test fun foregroundStopIsAccessibleWhileNotificationsAreDenied() {
        assertTestPlaying()
        assertStopWorks()
    }

    @Test fun newTaskDuringCountdownShowsStopWhenPlaybackStarts() {
        // launchApp uses CLEAR_TASK; the replacement Activity has a new ViewModel.
        actions.launchApp()
        assertFalse("Expected the replacement screen before playback began", isPlaying())
        assertTestPlaying()
        assertStopWorks()
    }

    @Test fun returnToSameTaskAfterPlaybackStartsShowsStop() {
        val task = context.getSystemService(ActivityManager::class.java).appTasks.single()
        actions.backgroundApp()
        actions.assertAppNotInForeground()
        assertFalse("Expected to leave before playback began", isPlaying())
        assertTestPlaying()
        actions.assertAppNotInForeground()
        // Bring the existing task back without launching a new intent or clearing it.
        task.moveToFront()
        assertStopWorks()
    }

    private fun assertStopWorks() {
        assertTrue(
            "Test alarm is playing but no Stop control is available in the foreground",
            device.wait(Until.hasObject(By.text(E2eTestConstants.STOP_LABEL)), 5_000L),
        )
        actions.holdStopAlarmOnScreen()
        await("Test alarm continued after user held Stop") { !isPlaying() }
    }

    @After fun resetBattery() {
        if (hostRun) actions.runShell("dumpsys battery reset")
    }

    private fun plugged() = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)

    private fun isPlaying(): Boolean {
        val audio = actions.runShell("dumpsys audio")
        check("players:" in audio) { "Android player state unavailable" }
        return audio.lineSequence().any { line ->
            "AudioPlaybackConfiguration" in line && "/${Process.myPid()} state:started" in line &&
                "usage=USAGE_ALARM" in line
        }
    }

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(150)
        }
        error(message)
    }
}
