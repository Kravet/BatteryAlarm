package com.example.batteryalarm.alarm

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.example.batteryalarm.analytics.AppAnalytics
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

/** Run on an isolated emulator with am instrument --no-hidden-api-checks.
 * The framework's Service.startForeground calls a controlled IActivityManager.
 */
@SdkSuppress(minSdkVersion = 31)
class ForegroundPromotionRegressionTest {
    @Test
    fun deniedNullIntent() = checkDenial(null)

    @Test
    fun deniedExplicitStart() = checkDenial(BatteryLowMonitoringService.startIntent(context))

    @Test
    fun allowedNullRestartAndExplicitStart() {
        val harness = Harness(deny = false)
        try {
            assertEquals(Service.START_STICKY, harness.service.onStartCommand(null, 0, 1))
            assertEquals(Service.START_STICKY, harness.service.onStartCommand(
                BatteryLowMonitoringService.startIntent(context), 0, 2,
            ))
            assertEquals(2, harness.promotions)
            assertEquals(listOf("initialization_succeeded", "initialization_succeeded"), harness.states)
        } finally {
            harness.service.onDestroy()
        }
    }

    private fun checkDenial(intent: Intent?) {
        val harness = Harness(deny = true)
        try {
            harness.service.onStartCommand(intent, 0, 1)
        } finally {
            assertEquals(1, harness.promotions)
            assertEquals(listOf("initialization_failed"), harness.states)
        }
    }

    private class Harness(val deny: Boolean) {
        val service = BatteryLowMonitoringService()
        var promotions = 0
        val states = mutableListOf<String>()

        init {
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
                            if (deny) throw ForegroundServiceStartNotAllowedException("controlled promotion denial")
                        }
                        null
                    }
                    "stopServiceToken" -> true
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
