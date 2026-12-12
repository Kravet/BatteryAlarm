package com.example.batteryalarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.example.batteryalarm.alarm.AndroidAlarmNotifier
import com.example.batteryalarm.alarm.BatteryLowMonitoringService
import com.example.batteryalarm.domain.MonitoringStatus
import com.example.batteryalarm.ui.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class MissedLowBatteryRecoveryE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val actions = E2eTestActions(context, UiDevice.getInstance(instrumentation), instrumentation)
    private val coordinator = (context.applicationContext as BatteryAlarmApp).alarmSettingsCoordinator
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @Before
    fun startWithHealthyUnpluggedBatteryAndMonitoringEnabled() {
        actions.prepareCleanTestState(resetBattery = true)
        actions.establishDisabledBaseline()
        actions.enableBatteryAlarm()
        awaitMonitoring(MonitoringStatus.Active)
        assertFalse("Battery should start above low warning", batteryStatus().isLow())
        assertFalse("No alarm has been posted in this battery episode", hasAlarmNotification())
    }

    @After
    fun cleanUp() {
        actions.runShell("dumpsys battery reset")
        actions.dismissAlarmUiIfVisible()
        actions.launchApp()
        actions.disableBatteryAlarm()
    }

    @Test
    fun enablingWhileAlreadyLowPostsAnAlarm() {
        actions.disableBatteryAlarm()
        awaitMonitoring(MonitoringStatus.Disabled)
        crossLowThreshold()
        actions.assertMonitoringServiceNotRunning()
        assertFalse(hasAlarmNotification())
        actions.enableBatteryAlarm()
        assertTrue(awaitAlarmNotification(timeoutMs = 10_000L))
    }

    @Test
    fun stillLowAfterAnEnabledMonitoringInterruptionPostsFirstAlarmOnRecovery() {
        interruptEnabledMonitoring()
        crossLowThreshold()
        actions.assertMonitoringServiceNotRunning()
        assertFalse("The alarm must not have already fired before recovery", hasAlarmNotification())

        recoverMonitoring()
        assertTrue(
            "Recovered monitoring never posted the low-battery alarm for the missed transition",
            awaitAlarmNotification(timeoutMs = 10_000L),
        )
    }

    @Test
    fun acknowledgedLowEpisodeDoesNotRingAgainOnRecovery() {
        crossLowThreshold()
        assertTrue("An ordinary system low event did not post the first alarm", awaitAlarmNotification(timeoutMs = 10_000L))
        actions.dismissAlarmUiIfVisible()
        assertFalse("The original alarm notification was not cleared", hasAlarmNotification())

        interruptEnabledMonitoring()
        assertTrue("There must not be a new battery episode", batteryStatus().isLow())
        recoverMonitoring()
        assertFalse("The acknowledged low battery alarm rang again", awaitAlarmNotification(timeoutMs = 2_500L))
    }

    @Test
    fun missedLowAlarmWaitsUntilUnplugged() {
        interruptEnabledMonitoring()
        crossLowThreshold()
        actions.runShell("dumpsys battery set ac 1")
        runBlocking {
            withTimeout(10_000L) {
                while (batteryStatus().getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) delay(50)
            }
        }
        assertTrue("The low flag should still be set while charging below the warning", batteryStatus().isLow())
        recoverMonitoring()
        assertFalse("The low battery alarm rang while plugged in", awaitAlarmNotification(timeoutMs = 2_500L))
        actions.runShell("dumpsys battery unplug")
        assertTrue("The missed alarm did not ring on unplug", awaitAlarmNotification(timeoutMs = 10_000L))
    }

    private fun interruptEnabledMonitoring() {
        actions.backgroundApp()
        assertTrue(context.stopService(BatteryLowMonitoringService.serviceIntent(context)))
        actions.waitForMonitoringServiceStopped()
        awaitMonitoring(MonitoringStatus.Deferred)
        assertTrue("Protection stayed enabled during recovery", actions.readPersistedAlarmEnabled())
    }

    private fun crossLowThreshold() {
        val systemLowReceived = CountDownLatch(1)
        val probe = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_LOW) systemLowReceived.countDown()
            }
        }
        ContextCompat.registerReceiver(
            context, probe, IntentFilter(Intent.ACTION_BATTERY_LOW), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        try {
            actions.runShell("dumpsys battery set level 10")
            assertTrue("Android did not emit low battery", systemLowReceived.await(10, TimeUnit.SECONDS))
            runBlocking {
                withTimeout(10_000L) {
                    while (!batteryStatus().isLow()) delay(50)
                }
            }
            assertEquals("The device is still unplugged", 0, batteryStatus().getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
        } finally {
            context.unregisterReceiver(probe)
        }
    }

    private fun recoverMonitoring() {
        context.startActivity(MainActivity.createIntent(context))
        awaitMonitoring(MonitoringStatus.Active)
        assertTrue("Protection setting remained enabled", actions.readPersistedAlarmEnabled())
    }

    private fun awaitAlarmNotification(timeoutMs: Long): Boolean = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            while (!hasAlarmNotification()) delay(100)
            true
        } ?: false
    }

    private fun awaitMonitoring(expected: MonitoringStatus) = runBlocking {
        withTimeout(15_000L) { coordinator.monitoringStatus.first { it == expected } }
    }

    private fun batteryStatus(): Intent =
        requireNotNull(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))

    private fun Intent.isLow() = getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)

    private fun hasAlarmNotification() =
        notifications.activeNotifications.any { it.id == AndroidAlarmNotifier.ALARM_NOTIFICATION_ID }
}
