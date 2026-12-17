package com.example.batteryalarm.ui

import androidx.annotation.StringRes
import com.example.batteryalarm.R
import com.example.batteryalarm.domain.MonitoringStatus
import com.example.batteryalarm.ui.privacy.PrivacySheetMode

data class MainUiState(
    val isEnabled: Boolean,
    val monitoringStatus: MonitoringStatus = MonitoringStatus.Checking,
    @param:StringRes val toggleContentDescriptionRes: Int,
    val isTestAlarmPending: Boolean,
    val testAlarmSecondsRemaining: Int? = null,
    val pendingUpdate: AppUpdateUiModel? = null,
    val analyticsEnabled: Boolean = false,
    val crashlyticsEnabled: Boolean = false,
    val decisionRecorded: Boolean = false,
    val privacySheetMode: PrivacySheetMode? = null,
    val isProtectionSettingKnown: Boolean = true,
) {
    val isPrivacySheetVisible: Boolean get() = privacySheetMode != null

    companion object {
        fun from(
            alarmEnabled: Boolean?,
            monitoringStatus: MonitoringStatus = MonitoringStatus.Checking,
            isTestAlarmPending: Boolean,
            testAlarmSecondsRemaining: Int? = null,
            pendingUpdate: AppUpdateUiModel? = null,
            analyticsEnabled: Boolean = false,
            crashlyticsEnabled: Boolean = false,
            decisionRecorded: Boolean = false,
            privacySheetMode: PrivacySheetMode? = null,
        ): MainUiState = MainUiState(
            isEnabled = alarmEnabled == true,
            isProtectionSettingKnown = alarmEnabled != null,
            monitoringStatus = monitoringStatus,
            toggleContentDescriptionRes = when (alarmEnabled) {
                true -> R.string.disable_battery_alarm
                false -> R.string.enable_battery_alarm
                null -> R.string.protection_status_unknown
            },
            isTestAlarmPending = isTestAlarmPending,
            testAlarmSecondsRemaining = testAlarmSecondsRemaining,
            pendingUpdate = pendingUpdate,
            analyticsEnabled = analyticsEnabled,
            crashlyticsEnabled = crashlyticsEnabled,
            decisionRecorded = decisionRecorded,
            privacySheetMode = privacySheetMode,
        )
    }
}
