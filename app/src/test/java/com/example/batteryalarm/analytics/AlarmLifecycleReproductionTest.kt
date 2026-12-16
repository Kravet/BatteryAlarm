package com.example.batteryalarm.analytics

import com.example.batteryalarm.di.DomainBindingsModule
import com.example.batteryalarm.domain.AlarmNotifier
import com.example.batteryalarm.domain.AlarmSoundPlayer
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStartResult
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.domain.AlarmVibrator
import com.example.batteryalarm.ui.AlarmViewModel
import com.example.batteryalarm.ui.feature.FeatureAlarmSettingsRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmLifecycleReproductionTest {
    @Test
    fun testAlarmDismissalReportsMatchingLifecycle() = runTest {
        val rig = Rig()
        val alarm = rig.startTest()
        rig.dismiss(alarm)
        assertEquals(listOf(started(alarm, "test"), stopped(alarm, "user_dismissed")), rig.events)
    }

    @Test
    fun lowAlarmDismissalReportsMatchingLifecycle() = runTest {
        val rig = Rig()
        val alarm = rig.startLow()
        rig.dismiss(alarm)
        assertEquals(
            listOf(started(alarm, "system_low_battery"), stopped(alarm, "user_dismissed")),
            rig.events,
        )
    }

    @Test
    fun testAlarmReplacedByLowReportsBothIndependentLifecycles() = runTest {
        val rig = Rig()
        val test = rig.startTest()
        val low = rig.startLow()
        assertNotEquals(test, low)
        rig.dismiss(low)

        // Physical requests are recorded separately from analytics. Verify the replacement
        // and cleanup first, so an unrelated failure cannot masquerade as missing telemetry.
        for (channel in rig.outputs) {
            assertEquals(
                listOf("start" to test, "stop" to test, "start" to low, "stop" to low),
                channel.operations,
            )
        }
        assertEquals(
            listOf(
                started(test, "test"),
                stopped(test, "replaced_by_real_alarm"),
                started(low, "system_low_battery"),
                stopped(low, "user_dismissed"),
            ),
            rig.events,
        )
    }

    private class Rig {
        val events = mutableListOf<Event>()
        private val reporter = FakeAppErrorReporter()
        private val sound = Output()
        private val vibration = Output()
        private val notification = Output()
        val outputs = listOf(sound, vibration, notification)

        private val controller = AnalyticsAlarmController(
            delegate = DomainBindingsModule.provideRawAlarmController(
                settingsRepository = FeatureAlarmSettingsRepository(enabled = true),
                soundPlayer = object : AlarmSoundPlayer {
                    override fun startLooping(reason: AlarmStartReason, alarmId: String?) = sound.start(alarmId)
                    override fun stop() = sound.stop()
                },
                vibrator = object : AlarmVibrator {
                    override fun startLooping(reason: AlarmStartReason, alarmId: String?) = vibration.start(alarmId)
                    override fun stop() = vibration.stop()
                },
                notifier = object : AlarmNotifier {
                    override fun showAlarmStarted(reason: AlarmStartReason, alarmId: String?) = notification.start(alarmId)
                    override fun clearAlarm() = notification.stop()
                },
            ),
            analytics = object : AppAnalytics by FakeAppAnalytics() {
                override fun logAlarmStarted(reason: String, hourOfDay: Int, alarmId: String?) {
                    events += Event("start", alarmId, reason)
                }

                override fun logAlarmStopped(reason: String, durationSec: Long?, alarmId: String?) {
                    events += Event("stop", alarmId, reason)
                }
            },
            errorReporter = reporter,
        )

        suspend fun startTest(): String = verifyStarted(
            controller.startAlarm(AlarmStartReason.TestAlarmFlow), AlarmStartReason.TestAlarmFlow,
        )

        suspend fun startLow(): String = verifyStarted(
            controller.startAlarm(AlarmStartReason.SystemLowBattery, "synthetic-low"),
            AlarmStartReason.SystemLowBattery,
        ).also { assertEquals("synthetic-low", it) }

        private fun verifyStarted(result: AlarmStartResult, reason: AlarmStartReason): String {
            assertTrue("Expected a successful start, got $result", result is AlarmStartResult.Started)
            val state = controller.state as AlarmState.Active
            assertEquals(AlarmStartResult.Started(state), result)
            assertEquals(reason, state.startReason)
            val id = requireNotNull(state.alarmId)
            assertTrue(id.isNotBlank())
            for (output in outputs) assertEquals(id, output.active)
            return id
        }

        fun dismiss(id: String) {
            val state = controller.state as AlarmState.Active
            assertEquals(id, state.alarmId)
            assertEquals(
                AlarmStopResult.Stopped(state, AlarmStopReason.UserDismissed),
                AlarmViewModel(controller).onDismissAlarmClick(id),
            )
            assertEquals(AlarmState.Idle, controller.state)
            assertTrue(outputs.all { it.active == null })
            assertTrue(reporter.reported.isEmpty())
        }
    }

    private class Output {
        var active: String? = null
            private set
        val operations = mutableListOf<Pair<String, String?>>()

        fun start(id: String?): Boolean {
            operations += "start" to id
            active = id
            return true
        }

        fun stop() {
            operations += "stop" to active
            active = null
        }
    }

    private data class Event(val kind: String, val id: String?, val reason: String)

    private companion object {
        fun started(id: String, reason: String) = Event("start", id, reason)
        fun stopped(id: String, reason: String) = Event("stop", id, reason)
    }
}
