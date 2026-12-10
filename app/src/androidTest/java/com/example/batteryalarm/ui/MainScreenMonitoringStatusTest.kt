package com.example.batteryalarm.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.batteryalarm.R
import com.example.batteryalarm.domain.MonitoringStatus
import com.example.batteryalarm.ui.theme.BatteryAlarmTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainScreenMonitoringStatusTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun enabledPreferenceDeferredByAndroidDoesNotClaimMonitoringIsReady() {
        composeRule.setContent {
            BatteryAlarmTheme {
                MainScreen(
                    uiState = MainUiState.from(
                        alarmEnabled = true,
                        monitoringStatus = MonitoringStatus.Deferred,
                        isTestAlarmPending = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAlarmToggleClick = {},
                    onTestAlarmClick = {},
                )
            }
        }

        val readyMessage = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getString(R.string.alarm_is_active)
        val deferredMessage = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getString(R.string.monitoring_status_deferred)
        composeRule.onNodeWithText(readyMessage).assertIsNotDisplayed()
        composeRule.onNodeWithText(deferredMessage).assertExists()
    }

    @Test
    fun activeMonitoringShowsReadyMessage() {
        composeRule.setContent {
            BatteryAlarmTheme {
                MainScreen(
                    uiState = MainUiState.from(
                        alarmEnabled = true,
                        monitoringStatus = MonitoringStatus.Active,
                        isTestAlarmPending = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAlarmToggleClick = {},
                    onTestAlarmClick = {},
                )
            }
        }

        val readyMessage = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getString(R.string.alarm_is_active)
        composeRule.onNodeWithText(readyMessage).assertExists()
    }
}
