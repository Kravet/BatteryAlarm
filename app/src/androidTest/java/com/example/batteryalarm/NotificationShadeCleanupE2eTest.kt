package com.example.batteryalarm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.example.batteryalarm.ui.MainActivity
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationShadeCleanupE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val actions = E2eTestActions(instrumentation.targetContext, device, instrumentation)

    @Test
    fun cleanupPreservesMainActivityWhenNotificationShadeIsAlreadyClosed() {
        actions.wakeAndUnlock()
        actions.grantPermissions()
        actions.launchApp()
        try {
            val original = checkNotNull(resumedMainActivity())
            var shadeRequested = false
            // Model a shade request that leaves the app in front. Keep real input and lifecycle.
            actions.dismissAlarmUiIfVisible { shadeRequested = true }

            assertTrue("Expected notification-shade cleanup", shadeRequested)
            actions.waitForMainScreen()
            assertSame("Cleanup must not navigate away or restart the app", original, resumedMainActivity())
        } finally {
            device.pressHome()
        }
    }

    private fun resumedMainActivity(): MainActivity? {
        var activity: MainActivity? = null
        instrumentation.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>()
                .singleOrNull()
        }
        return activity
    }
}
