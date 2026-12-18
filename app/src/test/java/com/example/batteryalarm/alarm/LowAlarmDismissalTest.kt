package com.example.batteryalarm.alarm

import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LowAlarmDismissalTest {
    @Test fun onlySuccessfulUserDismissalOfMatchingRealAlarmAcknowledgesIt() {
        val low = AlarmState.Active(AlarmStartReason.SystemLowBattery, "real")
        fun dismissal(state: AlarmState.Active) =
            AlarmStopResult.Stopped(state, AlarmStopReason.UserDismissed).dismissedLowEpisode()

        assertEquals("real", dismissal(low))
        assertNull(dismissal(low.copy(startReason = AlarmStartReason.TestAlarmFlow)))
        assertNull(dismissal(low.copy(alarmId = null)))
        assertNull(AlarmStopResult.Stopped(low, AlarmStopReason.PowerConnected).dismissedLowEpisode())
        assertNull(AlarmStopResult.Superseded.dismissedLowEpisode())
        assertNull(AlarmStopResult.AlreadyIdle.dismissedLowEpisode())
    }
}
