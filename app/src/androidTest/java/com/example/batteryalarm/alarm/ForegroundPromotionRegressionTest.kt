package com.example.batteryalarm.alarm

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.example.batteryalarm.BatteryAlarmApp
import com.example.batteryalarm.E2eTestActions
import com.example.batteryalarm.analytics.AppAnalytics
import com.example.batteryalarm.analytics.AppErrorReporter
import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.MonitoringStatus
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/** Run on an isolated emulator with am instrument --no-hidden-api-checks.
 * The framework's Service.startForeground calls a controlled IActivityManager.
 */
@SdkSuppress(minSdkVersion = 31)
class ForegroundPromotionRegressionTest {
    @Test
    fun deniedNullIntent() = checkDenial(null)

    @Test
    fun deniedExplicitStart() = checkDenial(
        BatteryLowMonitoringService.startIntent(context, "denied-explicit"), "denied-explicit",
    )

    @Test
    fun allowedNullRestartAndExplicitStart() {
        val harness = Harness(deny = false)
        try {
            assertEquals(Service.START_STICKY, harness.service.onStartCommand(null, 0, 1))
            assertEquals(Service.START_STICKY, harness.service.onStartCommand(
                BatteryLowMonitoringService.startIntent(context, "allowed-explicit"), 0, 2,
            ))
            assertEquals(2, harness.promotions)
            assertEquals(listOf(null, "allowed-explicit"), harness.attemptIds)
            assertEquals(listOf("initialization_succeeded", "initialization_succeeded"), harness.states)
            assertEquals(0, harness.serviceStopCount)
        } finally {
            harness.service.onDestroy()
        }
        assertEquals(1, harness.serviceStopCount)
        assertEquals(listOf(harness.serviceIds.first(), harness.serviceIds.first()), harness.serviceIds)
        assertEquals(harness.serviceIds.first(), harness.stoppedServiceId)
    }

    @Test
    fun callerLaunchTelemetryRecordsActivityVisibility() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val actions = E2eTestActions(context, UiDevice.getInstance(instrumentation), instrumentation)
        val app = context.applicationContext as Application
        val probe = ActivityVisibilityProbe()
        app.registerActivityLifecycleCallbacks(probe)
        try {
            actions.prepareCleanTestState()
            actions.establishDisabledBaseline()
            probe.awaitStartedActivities(instrumentation, expected = 1)
            val observedVisibility = mutableListOf<String?>()
            observedVisibility += recordCallerLaunchVisibility()

            actions.backgroundApp()
            probe.awaitStartedActivities(instrumentation, expected = 0)
            observedVisibility += recordCallerLaunchVisibility()
            assertEquals("caller launch lifecycle labels should match Activity visibility", listOf("visible", "background"), observedVisibility)
        } finally {
            app.unregisterActivityLifecycleCallbacks(probe)
            actions.backgroundApp()
            actions.launchApp()
            actions.disableBatteryAlarm()
        }
    }

    @Test
    fun nullIntentRestartTelemetryRecordsActivityVisibility() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val actions = E2eTestActions(context, UiDevice.getInstance(instrumentation), instrumentation)
        val app = context.applicationContext as Application
        val probe = ActivityVisibilityProbe()
        app.registerActivityLifecycleCallbacks(probe)
        try {
            actions.prepareCleanTestState()
            actions.establishDisabledBaseline()
            probe.awaitStartedActivities(instrumentation, expected = 1)
            val observedVisibility = mutableListOf<String>()
            observedVisibility += recordNullIntentRestartVisibility()

            actions.backgroundApp()
            probe.awaitStartedActivities(instrumentation, expected = 0)
            observedVisibility += recordNullIntentRestartVisibility()
            assertEquals("null-intent recreation lifecycle labels should match Activity visibility", listOf("visible", "background"), observedVisibility)
        } finally {
            app.unregisterActivityLifecycleCallbacks(probe)
            actions.backgroundApp()
            actions.launchApp()
            actions.disableBatteryAlarm()
        }
    }

    @Test
    fun resumeAfterPromotionDenialRestoresBatteryLowAlarm() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val actions = E2eTestActions(context, UiDevice.getInstance(instrumentation), instrumentation)
        actions.prepareCleanTestState(resetBattery = true)
        try {
            actions.launchApp()
            actions.enableBatteryAlarm()
            actions.waitForMonitoringService()
            actions.backgroundApp()
            context.stopService(BatteryLowMonitoringService.serviceIntent(context))
            actions.waitForMonitoringServiceStopped()
            val harness = Harness(deny = true)
            harness.service.coordinator = (context.applicationContext as BatteryAlarmApp).alarmSettingsCoordinator
            assertEquals(Service.START_NOT_STICKY, harness.service.onStartCommand(null, 0, 1))
            assertEquals(true, actions.readPersistedAlarmEnabled())
            actions.assertMonitoringServiceNotRunning()
            actions.launchApp()
            actions.waitForMonitoringService()
            actions.backgroundApp()
            actions.triggerSystemBatteryLow()
            actions.assertAlarmIsActive()
        } finally {
            actions.runShell("dumpsys battery reset")
            actions.dismissAlarmUiIfVisible()
            actions.launchApp()
            actions.disableBatteryAlarm()
        }
    }

    private fun checkDenial(intent: Intent?, attemptId: String? = null) {
        val harness = Harness(deny = true)
        assertEquals(Service.START_NOT_STICKY, harness.service.onStartCommand(intent, 0, 1))
        assertEquals(1, harness.promotions)
        assertEquals(listOf("promotion_deferred"), harness.states)
        assertEquals(listOf(false), harness.results)
        assertEquals(listOf(attemptId), harness.attemptIds)
        assertEquals(listOf(1), harness.stoppedIds)
        harness.service.onDestroy()
        assertEquals(0, harness.serviceStopCount)
    }

    private fun recordCallerLaunchVisibility(): String? {
        val launches = mutableListOf<List<Any?>>()
        val analytics = recordingAnalytics(launches = launches)
        val requestContext = RecordingStartContext(context)
        val monitoring = AndroidBatteryLowMonitoring(
            appContext = requestContext,
            analytics = analytics,
            errorReporter = object : AppErrorReporter {
                override fun recordNonFatal(stage: String, exception: Exception) =
                    throw AssertionError("Unexpected error report: $stage", exception)
            },
        )

        try {
            assertEquals(true, monitoring.setEnabled(true, attemptId = "visibility-test"))
            assertEquals(1, requestContext.startRequests)
            val (_, _, _, visibility, monitoringId) = launches.single()
            assertEquals("visibility-test", monitoringId)
            return visibility?.toString()
        } finally {
            monitoring.setEnabled(false, attemptId = null)
        }
    }

    private fun recordNullIntentRestartVisibility(): String {
        val harness = Harness(deny = false)
        try {
            assertEquals(Service.START_STICKY, harness.service.onStartCommand(null, 0, 1))
            val startEvent = harness.lifecycleEvents.single { it.first == "null_intent_start" }
            return startEvent.second
        } finally {
            harness.service.onDestroy()
        }
    }

    private fun recordingAnalytics(
        launches: MutableList<List<Any?>> = mutableListOf(),
        lifecycleEvents: MutableList<Pair<String, String>> = mutableListOf(),
    ): AppAnalytics = Proxy.newProxyInstance(
        AppAnalytics::class.java.classLoader,
        arrayOf(AppAnalytics::class.java),
    ) { _, method, args ->
        when (method.name) {
            "logMonitoringLaunch" -> launches += args!!.toList()
            "logMonitoringServiceLifecycle" -> lifecycleEvents += args!![0] as String to args[1] as String
        }
        null
    } as AppAnalytics

    private class RecordingStartContext(base: Context) : ContextWrapper(base) {
        var startRequests = 0
            private set

        override fun startForegroundService(service: Intent): ComponentName {
            startRequests += 1
            return ComponentName(packageName, service.component?.className ?: "missing")
        }

        override fun stopService(name: Intent): Boolean = true
    }

    private class ActivityVisibilityProbe : Application.ActivityLifecycleCallbacks {
        @Volatile
        private var startedActivities = 0

        fun awaitStartedActivities(instrumentation: android.app.Instrumentation, expected: Int) {
            val deadline = SystemClock.uptimeMillis() + 5_000L
            while (SystemClock.uptimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                if (startedActivities == expected) return
                SystemClock.sleep(50L)
            }
            assertEquals("timed out waiting for Activity visibility count", expected, startedActivities)
        }

        override fun onActivityStarted(activity: android.app.Activity) {
            startedActivities += 1
        }

        override fun onActivityStopped(activity: android.app.Activity) {
            startedActivities = (startedActivities - 1).coerceAtLeast(0)
        }

        override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityResumed(activity: android.app.Activity) = Unit
        override fun onActivityPaused(activity: android.app.Activity) = Unit
        override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: android.app.Activity) = Unit
    }

    @Test
    fun unrelatedPromotionFailureStillPropagates() {
        val failure = IllegalStateException("unrelated promotion failure")
        val harness = Harness(deny = true, failure = failure)
        try {
            harness.service.onStartCommand(null, 0, 1)
            fail("Expected unrelated promotion failure")
        } catch (exception: IllegalStateException) {
            assertSame(failure, exception)
        }
        assertEquals(listOf("initialization_failed"), harness.states)
        assertEquals(emptyList<Boolean>(), harness.results)
        assertEquals(emptyList<Int>(), harness.stoppedIds)
    }

    private class Harness(
        val deny: Boolean,
        val failure: IllegalStateException = ForegroundServiceStartNotAllowedException("controlled promotion denial"),
    ) {
        val service = BatteryLowMonitoringService()
        var promotions = 0
        val results = mutableListOf<Boolean>()
        val attemptIds = mutableListOf<String?>()
        val serviceIds = mutableListOf<String>()
        var stoppedServiceId: String? = null
        val stoppedIds = mutableListOf<Int>()
        var serviceStopCount = 0
        val states = mutableListOf<String>()
        val lifecycleEvents = mutableListOf<Pair<String, String>>()

        init {
            service.coordinator = object : AlarmSettingsCoordinator {
                private val status = MutableStateFlow(MonitoringStatus.Checking)
                override val protectionEnabled = MutableStateFlow<Boolean?>(null)
                override val monitoringStatus: StateFlow<MonitoringStatus> = status.asStateFlow()
                override fun start() = error("Unexpected start")
                override fun retryDeferredStart() = error("Unexpected immediate retry")
                override fun onMonitoringPromotionResult(attemptId: String?, serviceId: String, promoted: Boolean) {
                    results += promoted
                    attemptIds += attemptId
                    serviceIds += serviceId
                }
                override fun onMonitoringStartFailed(attemptId: String?) = Unit
                override fun onMonitoringServiceStopped(serviceId: String) {
                    serviceStopCount++
                    stoppedServiceId = serviceId
                }
            }
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
                .apply { isAccessible = true }.invoke(service, context)
            Service::class.java.getDeclaredField("mClassName").apply { isAccessible = true }
                .set(service, service.javaClass.name)
            val manager = Service::class.java.getDeclaredField("mActivityManager")
            manager.isAccessible = true
            manager.set(service, Proxy.newProxyInstance(manager.type.classLoader, arrayOf(manager.type)) { _, method, args ->
                when (method.name) {
                    "setServiceForeground" -> {
                        if (args!![3] != null) {
                            promotions++
                            if (deny) throw failure
                        }
                        null
                    }
                    "stopServiceToken" -> {
                        stoppedIds += args!![2] as Int
                        true
                    }
                    else -> error("Unexpected activity manager call: ${method.name}")
                }
            })
            service.analytics = Proxy.newProxyInstance(
                AppAnalytics::class.java.classLoader, arrayOf(AppAnalytics::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "logMonitoringStateChanged" -> states += args!![0] as String
                    "logMonitoringServiceLifecycle" -> lifecycleEvents += args!![0] as String to args[1] as String
                }
                null
            } as AppAnalytics
        }
    }

    private companion object {
        val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    }
}
