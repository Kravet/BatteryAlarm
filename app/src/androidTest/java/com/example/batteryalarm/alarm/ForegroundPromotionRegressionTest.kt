package com.example.batteryalarm.alarm

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.example.batteryalarm.BatteryAlarmApp
import com.example.batteryalarm.E2eTestActions
import com.example.batteryalarm.analytics.AppAnalytics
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

        init {
            service.coordinator = object : AlarmSettingsCoordinator {
                private val status = MutableStateFlow(MonitoringStatus.Checking)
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
                if (method.name == "logMonitoringStateChanged") states += args!![0] as String
                null
            } as AppAnalytics
        }
    }

    private companion object {
        val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    }
}
