package com.example.batteryalarm.alarm

import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStartResult
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.domain.MonitoringStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TestAlarmStopFallbackTest {
    private val test = AlarmState.Active(AlarmStartReason.TestAlarmFlow, "test")
    private val real = AlarmState.Active(AlarmStartReason.SystemLowBattery, "real")

    @Test fun onlyIdentifiedTestPlaybackNeedsFallback() {
        assertEquals("test", test.testId())
        assertNull(test.copy(alarmId = null).testId())
        assertNull(real.testId())
        assertNull(AlarmState.Idle.testId())
    }

    @Test fun noDuplicateStopWhenMonitoringIsActive() {
        val controller = Controller(test)
        controller.stopUnmonitoredTest(MonitoringStatus.Active)
        assertEquals(test, controller.state)
        assertEquals(0, controller.stops)
    }

    @Test fun powerStopsOnlyTheIdentifiedTestWhenMonitoringIsUnavailable() {
        for (status in MonitoringStatus.entries.filterNot { it == MonitoringStatus.Active }) {
            val controller = Controller(test)
            controller.stopUnmonitoredTest(status)
            controller.stopUnmonitoredTest(status)
            assertEquals(AlarmState.Idle, controller.state)
            assertEquals(1, controller.stops)
            val actual = Controller(real)
            actual.stopUnmonitoredTest(status)
            assertEquals(real, actual.state)
            assertEquals(0, actual.stops)
        }
    }

    @Test fun realAlarmReplacingTestDuringStopSurvives() {
        val controller = Controller(test, replacement = real)
        controller.stopUnmonitoredTest(MonitoringStatus.Disabled)
        assertEquals(real, controller.state)
        assertEquals(0, controller.stops)
    }

    private class Controller(
        override var state: AlarmState,
        val replacement: AlarmState? = null,
    ) : AlarmController {
        var stops = 0

        override suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult = error("Unexpected start")
        override fun stopAlarm(reason: AlarmStopReason): AlarmStopResult = error("Unscoped stop")

        override fun stopAlarm(reason: AlarmStopReason, expectedAlarmId: String): AlarmStopResult {
            assertEquals(AlarmStopReason.PowerConnected, reason)
            assertEquals("test", expectedAlarmId)
            replacement?.let { state = it }
            val active = state as? AlarmState.Active ?: return AlarmStopResult.AlreadyIdle
            if (active.alarmId != expectedAlarmId) return AlarmStopResult.Superseded
            stops++
            state = AlarmState.Idle
            return AlarmStopResult.Stopped(active, reason)
        }
    }
}
