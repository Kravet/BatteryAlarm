package com.example.batteryalarm.alarm

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.batteryalarm.di.DomainBindingsModule
import com.example.batteryalarm.domain.AlarmNotifier
import com.example.batteryalarm.domain.AlarmSettingsRepository
import com.example.batteryalarm.domain.AlarmSoundPlayer
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.domain.AlarmVibrator
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BatteryLowAlarmHandlerOrderingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dispatcher = NewestFirstDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val outputs = mutableListOf<String>()
    private val completions = mutableListOf<String>()
    private var readEnabled: suspend () -> Boolean = { true }
    private var failStart = false
    private val controller = DomainBindingsModule.provideRawAlarmController(
        settingsRepository = object : AlarmSettingsRepository {
            override val alarmEnabled = flowOf(true)
            override suspend fun isAlarmEnabled(): Boolean = readEnabled()
            override suspend fun setAlarmEnabled(enabled: Boolean) = Unit
            override suspend fun toggleAlarmEnabled() = Unit
        },
        soundPlayer = object : AlarmSoundPlayer {
            override fun startLooping(reason: AlarmStartReason, alarmId: String?): Boolean {
                if (failStart) throw IllegalStateException("audio output failed")
                outputs += "start:$reason"
                return true
            }

            override fun stop() {
                outputs += "stop"
            }
        },
        vibrator = object : AlarmVibrator {
            override fun startLooping(reason: AlarmStartReason, alarmId: String?) = !failStart
            override fun stop() = Unit
        },
        notifier = object : AlarmNotifier {
            override fun showAlarmStarted(reason: AlarmStartReason, alarmId: String?) = !failStart
            override fun clearAlarm() = Unit
        },
    )
    private val handler = BatteryLowAlarmHandler(controller, scope)

    @After
    fun finishScope() {
        scope.cancel()
        dispatcher.runAll()
    }

    @Test
    fun newerPowerConnectionPreventsOlderUndispatchedLowFromSounding() {
        receiveLow()
        receivePowerConnected()

        dispatcher.runAll()

        assertEquals(AlarmState.Idle, controller.state)
        assertEquals(emptyList<String>(), outputs)
        assertEquals(listOf("low", "power"), completions.sorted())
    }

    @Test
    fun newerLowStillSoundsWhenAnOlderPowerConnectionHasNotRunYet() {
        receivePowerConnected()
        receiveLow()

        dispatcher.runAll()

        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery), controller.state)
        assertEquals(listOf("start:SystemLowBattery"), outputs)
        assertEquals(listOf("low", "power"), completions.sorted())
    }

    @Test
    fun onlyTheLowAfterTheLastOfConsecutivePowerConnectionsSounds() {
        receiveLow()
        receivePowerConnected()
        receiveLow()
        receivePowerConnected()
        receiveLow()

        dispatcher.runAll()

        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery), controller.state)
        assertEquals(listOf("start:SystemLowBattery"), outputs)
        assertEquals(listOf("low", "low", "low", "power", "power"), completions.sorted())
    }

    @Test
    fun powerConnectionStopsAnAlreadyPlayingAlarm() {
        receiveLow()
        dispatcher.runAll()
        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery), controller.state)

        receivePowerConnected()
        dispatcher.runAll()

        assertEquals(AlarmState.Idle, controller.state)
        assertEquals(listOf("start:SystemLowBattery", "stop"), outputs)
        assertEquals(listOf("low", "power"), completions.sorted())
    }

    @Test
    fun powerConnectionStopsPlayingWhileAnotherLowIsWaitingOnSettings() {
        receiveLow()
        dispatcher.runAll()
        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery), controller.state)

        val settings = CompletableDeferred<Boolean>()
        readEnabled = { settings.await() }
        receiveLow()
        dispatcher.runAll()
        assertEquals(listOf("low"), completions)

        receivePowerConnected()
        dispatcher.runAll()
        assertEquals(AlarmState.Idle, controller.state)
        assertEquals(listOf("start:SystemLowBattery", "stop"), outputs)
        assertEquals(listOf("low", "low", "power"), completions.sorted())

        settings.complete(true)
        dispatcher.runAll()
        assertEquals(AlarmState.Idle, controller.state)
        assertEquals(listOf("start:SystemLowBattery", "stop"), outputs)
        assertEquals(listOf("low", "low", "power"), completions.sorted())
    }

    @Test
    fun anOutputFailureFinishesTheBroadcastAndDoesNotBreakTheNextLow() {
        failStart = true
        receiveLow()
        dispatcher.runAll()
        assertEquals(listOf("low"), completions)
        assertEquals(AlarmState.Idle, controller.state)

        failStart = false
        receiveLow()
        dispatcher.runAll()

        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery), controller.state)
        assertEquals(listOf("stop", "start:SystemLowBattery"), outputs)
        assertEquals(listOf("low", "low"), completions)
    }

    @Test
    fun disabledSettingsStillBlockLowBatterySound() {
        readEnabled = { false }
        receiveLow()
        dispatcher.runAll()

        assertEquals(AlarmState.Idle, controller.state)
        assertEquals(emptyList<String>(), outputs)
        assertEquals(listOf("low"), completions)
    }

    @Test
    fun matchingNotificationDismissalCancelsLowSuspendedOnSettings() {
        val checkpoint = BatteryLowRecoveryCheckpoint.get(context)
        checkpoint.prepareEnable()
        try {
            val episode = requireNotNull(checkpoint.beginLiveLow())
            val settings = CompletableDeferred<Boolean>()
            readEnabled = { settings.await() }
            handler.handleBatteryLow(context, episode) { completions += "low" }
            dispatcher.runAll()

            val stop = controller.stopAlarm(AlarmStopReason.UserDismissed, episode)
            assertEquals(AlarmStopResult.Superseded, stop)
            handler.recordDismissal(context, stop, episode)
            dispatcher.runAll()

            settings.complete(true)
            dispatcher.runAll()
            assertEquals(emptyList<String>(), outputs)
            assertEquals(AlarmState.Idle, controller.state)
            assertEquals(listOf("low"), completions)
        } finally {
            checkpoint.disarm()
        }
    }

    private fun receiveLow() = handler.handleBatteryLow(context) { completions += "low" }

    private fun receivePowerConnected() = handler.handlePowerConnected { completions += "power" }

    // IO work is not FIFO: run the most recently dispatched coroutine first, without timing.
    private class NewestFirstDispatcher : CoroutineDispatcher() {
        private val queued = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued.addLast(block)
        }

        fun runAll() {
            while (queued.isNotEmpty()) {
                queued.removeLast().run()
            }
        }
    }
}
