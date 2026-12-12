package com.example.batteryalarm

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies the simulated low-battery path starts the Android media player while the app is backgrounded. */
@RunWith(AndroidJUnit4::class)
class LowBatteryPlaybackE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var actions: E2eTestActions

    @Before
    fun setUp() {
        actions = E2eTestActions(context, device, instrumentation)
        actions.prepareCleanTestState(resetBattery = true)
        actions.runShell("cmd deviceidle unforce")
    }

    @After
    fun tearDown() {
        runCatching {
            actions.wakeAndUnlock()
            actions.runShell("cmd deviceidle unforce")
            actions.dismissAlarmUiIfVisible()
            actions.runShell("dumpsys battery reset")
            actions.launchApp()
            actions.disableBatteryAlarm()
        }
        device.pressHome()
    }

    @Test
    fun simulatedBatteryLowStartsMediaPlayerWhileAppIsBackgrounded() {
        actions.launchApp()
        actions.enableBatteryAlarm()
        E2eAlarmLog.awaitMonitoringStarted(actions::runShell)

        actions.backgroundApp()
        actions.runShell("dumpsys battery set level 50")
        actions.runShell("dumpsys battery set level 10")
        E2eAlarmLog.awaitBatteryLowHandled(actions::runShell)
        E2eAlarmLog.awaitSystemAlarmStarted(actions::runShell)

        val deadline = SystemClock.uptimeMillis() + MEDIA_PLAYER_START_TIMEOUT_MS
        val activeAlarmPlayer = Regex(
            "AudioPlaybackConfiguration piid:\\d+ .*u/pid:${context.applicationInfo.uid}/\\d+ " +
                "state:started attr:AudioAttributes: usage=USAGE_ALARM",
        )
        var isPlaying = false
        while (SystemClock.uptimeMillis() < deadline) {
            val audioDump = actions.runShell("dumpsys audio")
            if (activeAlarmPlayer.containsMatchIn(audioDump)) {
                isPlaying = true
                break
            }
            SystemClock.sleep(500)
        }

        assertTrue(
            "Android MediaPlayer did not start after the simulated low-battery event",
            isPlaying,
        )
    }

    private companion object {
        const val MEDIA_PLAYER_START_TIMEOUT_MS = 10_000L
    }
}
