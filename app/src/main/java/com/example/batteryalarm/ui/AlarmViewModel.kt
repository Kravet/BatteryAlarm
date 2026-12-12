package com.example.batteryalarm.ui

import androidx.lifecycle.ViewModel
import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class AlarmViewModel @Inject constructor(
    private val alarmController: AlarmController,
) : ViewModel() {
    fun isAlarmActive(): Boolean = alarmController.state is AlarmState.Active

    fun activeAlarmStartReason(): AlarmStartReason? =
        (alarmController.state as? AlarmState.Active)?.startReason

    fun activeAlarmId(): String? = (alarmController.state as? AlarmState.Active)?.alarmId

    fun onDismissAlarmClick(alarmId: String? = null): AlarmStopResult =
        if (alarmId == null) alarmController.stopAlarm(AlarmStopReason.UserDismissed)
        else alarmController.stopAlarm(AlarmStopReason.UserDismissed, alarmId)
}
