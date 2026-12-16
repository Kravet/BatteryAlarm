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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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

    @Test
    fun disabledLowDoesNotTerminateTestAlarm() = runTest {
        val rig = Rig(enabled = false)
        val test = rig.startTest()

        assertEquals(AlarmStartResult.Disabled, rig.startRawLow())
        assertEquals(listOf(started(test, "test")), rig.events)
        assertTrue(rig.outputs.all { it.active == test })
        rig.dismiss(test)
    }

    @Test
    fun failedLowStillTerminatesTestBeforeReportingOriginalStartFailure() = runTest {
        val failure = IllegalStateException("synthetic LOW sound failure")
        val rig = Rig(failLowSound = failure, allowOtherLowOutputs = false)
        val test = rig.startTest()

        assertSame(failure, rig.lowException())
        assertEquals(AlarmState.Idle, rig.state)
        assertTrue(rig.outputs.all { it.active == null })
        assertEquals(
            listOf(
                started(test, "test"),
                stopped(test, "replaced_by_real_alarm"),
                Event("failed:system_low_battery", "synthetic-low", "start_exception"),
            ),
            rig.events,
        )
        assertEquals(listOf("alarm_start" to failure), rig.reporter.reported)
    }

    @Test
    fun cleanupExceptionAndPartialLowStartupDoNotLoseCommittedTestTerminal() = runTest {
        val rig = Rig(
            failLowSound = IllegalStateException("synthetic LOW sound failure"),
            failTestSoundCleanup = true,
        )
        val test = rig.startTest()
        val low = (rig.startRawLow() as AlarmStartResult.Started).state.alarmId
        assertEquals("synthetic-low", low)
        assertEquals(AlarmState.Active(AlarmStartReason.SystemLowBattery, low), rig.state)
        assertEquals(AlarmStopResult.Superseded, rig.dismissStale(test))
        assertEquals(
            listOf(started(test, "test"), stopped(test, "replaced_by_real_alarm"),
                started(requireNotNull(low), "system_low_battery")),
            rig.events,
        )
        assertTrue(rig.reporter.reported.isEmpty())
    }

    @Test
    fun cancelledLowOutputReportsOnlyCommittedTestTerminalAndRethrowsCancellation() = runTest {
        val cancellation = CancellationException("synthetic LOW cancellation")
        val rig = Rig(failLowSound = cancellation, allowOtherLowOutputs = false)
        val test = rig.startTest()

        assertSame(cancellation, rig.lowException())
        assertEquals(AlarmState.Idle, rig.state)
        assertEquals(listOf(started(test, "test"), stopped(test, "replaced_by_real_alarm")), rig.events)
        assertTrue(rig.reporter.reported.isEmpty())
    }

    private class Rig(
        enabled: Boolean = true,
        private val failLowSound: Exception? = null,
        private val allowOtherLowOutputs: Boolean = true,
        private val failTestSoundCleanup: Boolean = false,
    ) {
        val events = mutableListOf<Event>()
        val reporter = FakeAppErrorReporter()
        private val sound = Output()
        private val vibration = Output()
        private val notification = Output()
        val outputs = listOf(sound, vibration, notification)

        private val controller = AnalyticsAlarmController(
            delegate = DomainBindingsModule.provideRawAlarmController(
                settingsRepository = FeatureAlarmSettingsRepository(enabled = enabled),
                soundPlayer = object : AlarmSoundPlayer {
                    override fun startLooping(reason: AlarmStartReason, alarmId: String?): Boolean {
                        if (reason == AlarmStartReason.SystemLowBattery) {
                            failLowSound?.let { throw it }
                        }
                        return sound.start(alarmId)
                    }

                    override fun stop() {
                        val wasActive = sound.active != null
                        sound.stop()
                        if (wasActive && failTestSoundCleanup) error("synthetic Test cleanup failure")
                    }
                },
                vibrator = object : AlarmVibrator {
                    override fun startLooping(reason: AlarmStartReason, alarmId: String?) =
                        supportsOtherOutput(reason) && vibration.start(alarmId)
                    override fun stop() = vibration.stop()
                },
                notifier = object : AlarmNotifier {
                    override fun showAlarmStarted(reason: AlarmStartReason, alarmId: String?) =
                        supportsOtherOutput(reason) && notification.start(alarmId)
                    override fun clearAlarm() = notification.stop()
                },
            ),
            analytics = object : AppAnalytics by FakeAppAnalytics() {
                override fun logAlarmStartFailed(source: String, reason: String, alarmId: String?) {
                    events += Event("failed:$source", alarmId, reason)
                }

                override fun logAlarmStarted(reason: String, hourOfDay: Int, alarmId: String?) {
                    events += Event("start", alarmId, reason)
                }

                override fun logAlarmStopped(reason: String, durationSec: Long?, alarmId: String?) {
                    events += Event("stop", alarmId, reason)
                }
            },
            errorReporter = reporter,
        )

        val state get() = controller.state

        private fun supportsOtherOutput(reason: AlarmStartReason) =
            reason != AlarmStartReason.SystemLowBattery || allowOtherLowOutputs

        suspend fun startRawLow() =
            controller.startAlarm(AlarmStartReason.SystemLowBattery, "synthetic-low")

        suspend fun lowException(): Exception {
            try {
                startRawLow()
            } catch (exception: Exception) {
                return exception
            }
            error("Expected LOW startup to throw")
        }

        fun dismissStale(id: String) = AlarmViewModel(controller).onDismissAlarmClick(id)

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
