package com.example.batteryalarm.ui

import com.example.batteryalarm.alarm.BatteryLowAlarmHandler
import com.example.batteryalarm.FakeAlarmSettingsCoordinator
import com.example.batteryalarm.analytics.FakeAppAnalytics
import com.example.batteryalarm.R
import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.di.DomainBindingsModule
import com.example.batteryalarm.domain.AlarmSettingsCoordinator
import com.example.batteryalarm.domain.BatteryLowMonitoring
import com.example.batteryalarm.domain.MonitoringStatus
import java.io.IOException
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStartResult
import com.example.batteryalarm.domain.AlarmSettingsRepository
import com.example.batteryalarm.domain.AlarmState
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import com.example.batteryalarm.domain.privacy.PrivacyConsent
import com.example.batteryalarm.domain.update.AppUpdate
import com.example.batteryalarm.domain.update.AppUpdateChecker
import com.example.batteryalarm.domain.update.UpdateCheckAttemptStore
import com.example.batteryalarm.domain.update.UpdateCheckResult
import com.example.batteryalarm.privacy.InMemoryPrivacyConsentRepository
import com.example.batteryalarm.ui.feature.AlarmFeature
import com.example.batteryalarm.ui.feature.PrivacyFeature
import com.example.batteryalarm.ui.feature.UpdateFeature
import com.example.batteryalarm.ui.privacy.PrivacySheetMode
import com.example.batteryalarm.update.UpdateOpener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun TestScope.createViewModel(
        alarmSettingsRepository: AlarmSettingsRepository = FakeAlarmSettingsRepository(enabled = false),
        settingsCoordinator: AlarmSettingsCoordinator =
            FakeAlarmSettingsCoordinator(alarmSettingsRepository.alarmEnabled, backgroundScope),
        alarmController: FakeAlarmController = FakeAlarmController(),
        checkForAppUpdate: AppUpdateChecker = disabledUpdateChecker(),
        updateCheckAttemptStore: UpdateCheckAttemptStore = InMemoryUpdateCheckAttemptStore(),
        updateOpener: FakeUpdateOpener = FakeUpdateOpener(),
        analytics: FakeAppAnalytics = FakeAppAnalytics(),
        privacyConsentRepository: InMemoryPrivacyConsentRepository = InMemoryPrivacyConsentRepository(),
    ): MainViewModel {
        val handler = BatteryLowAlarmHandler(
            alarmController = alarmController,
            scope = this,
        )
        return MainViewModel(
            alarm = AlarmFeature(
                settingsRepository = alarmSettingsRepository,
                alarmSettingsCoordinator = settingsCoordinator,
                batteryLowAlarmHandler = handler,
                alarmController = alarmController,
                analytics = analytics,
            ),
            updates = UpdateFeature(
                checkForAppUpdate = checkForAppUpdate,
                attemptStore = updateCheckAttemptStore,
                updateOpener = updateOpener,
                analytics = analytics,
                alarmController = alarmController,
            ),
            privacy = PrivacyFeature(repository = privacyConsentRepository),
        )
    }

    private fun disabledUpdateChecker(): AppUpdateChecker = AppUpdateChecker { UpdateCheckResult.Disabled }

    private fun availableUpdateChecker(
        update: AppUpdate = AppUpdate(
            versionName = "1.1.0",
            releaseNotes = "Notes",
            releasePageUrl = "https://github.com/example/repo/releases/tag/v1.1.0",
        ),
    ): AppUpdateChecker = AppUpdateChecker { UpdateCheckResult.Available(update) }

    private fun pendingWithinIntervalChecker(
        store: InMemoryUpdateCheckAttemptStore,
    ): AppUpdateChecker = AppUpdateChecker {
        UpdateCheckResult.Available(requireNotNull(store.pendingUpdate))
    }

    @Test
    fun `composes alarm update and privacy states without overwriting each other`() = runTest {
        val store = InMemoryUpdateCheckAttemptStore()
        val consent = InMemoryPrivacyConsentRepository(
            PrivacyConsent(
                analyticsEnabled = true,
                crashlyticsEnabled = false,
                decisionRecorded = true,
                consentTextVersion = PrivacyConsent.CONSENT_TEXT_VERSION,
            ),
        )
        val viewModel = createViewModel(
            alarmSettingsRepository = FakeAlarmSettingsRepository(enabled = true),
            checkForAppUpdate = availableUpdateChecker(),
            updateCheckAttemptStore = store,
            privacyConsentRepository = consent,
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isEnabled)
        assertTrue(viewModel.uiState.value.analyticsEnabled)
        assertFalse(viewModel.uiState.value.crashlyticsEnabled)
        assertEquals("1.1.0", viewModel.uiState.value.pendingUpdate?.versionName)

        viewModel.onPrivacyDiagnosticsClick()
        runCurrent()
        assertEquals(PrivacySheetMode.SETTINGS, viewModel.uiState.value.privacySheetMode)
        assertTrue(viewModel.uiState.value.isEnabled)
        assertEquals("1.1.0", viewModel.uiState.value.pendingUpdate?.versionName)

        viewModel.onUpdateClick()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingUpdate)
        assertTrue(viewModel.uiState.value.isEnabled)
        assertEquals(PrivacySheetMode.SETTINGS, viewModel.uiState.value.privacySheetMode)
    }

    @Test
    fun `test alarm countdown preserves unrelated privacy and update state`() = runTest {
        val store = InMemoryUpdateCheckAttemptStore()
        val viewModel = createViewModel(
            checkForAppUpdate = availableUpdateChecker(),
            updateCheckAttemptStore = store,
        )
        advanceUntilIdle()

        viewModel.onTestAlarmClick()
        runCurrent()
        assertTrue(viewModel.uiState.value.isTestAlarmPending)
        assertEquals("1.1.0", viewModel.uiState.value.pendingUpdate?.versionName)
        assertEquals(PrivacySheetMode.ONBOARDING, viewModel.uiState.value.privacySheetMode)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_TICK_MS)
        runCurrent()
        assertEquals(3, viewModel.uiState.value.testAlarmSecondsRemaining)
        assertEquals("1.1.0", viewModel.uiState.value.pendingUpdate?.versionName)
        assertEquals(PrivacySheetMode.ONBOARDING, viewModel.uiState.value.privacySheetMode)
    }

    @Test
    fun `read failure recovers ON and Active on the same screen before the next toggle`() = runTest {
        val repository = RecoveringSettingsRepository()
        val fakeMonitor = RecordingMonitoring()
        val controller = FakeAlarmController()
        val coordinator = DomainBindingsModule.provideAlarmSettingsCoordinator(
            repository, fakeMonitor, controller, backgroundScope,
        )
        coordinator.start()
        val viewModel = createViewModel(
            alarmSettingsRepository = repository,
            settingsCoordinator = coordinator,
            alarmController = controller,
        )
        runCurrent()
        assertTrue(repository.readFailures > 0)

        repository.canRead = true
        advanceTimeBy(1_000)
        runCurrent()
        coordinator.onMonitoringPromotionResult(
            requireNotNull(fakeMonitor.attemptId), serviceId = "service", promoted = true,
        )
        runCurrent()

        assertEquals(MonitoringStatus.Active, viewModel.uiState.value.monitoringStatus)
        assertEquals(R.string.disable_battery_alarm, viewModel.uiState.value.toggleContentDescriptionRes)
        assertTrue(viewModel.uiState.value.isEnabled)
        assertTrue(repository.writes.isEmpty())

        viewModel.onAlarmToggleClick()
        runCurrent()
        assertEquals(listOf(false), repository.writes)
        assertEquals(MonitoringStatus.Disabled, viewModel.uiState.value.monitoringStatus)
        assertFalse(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `unread settings do not offer Enable or allow mutating persisted ON`() = runTest {
        val repository = RecoveringSettingsRepository()
        val coordinator = DomainBindingsModule.provideAlarmSettingsCoordinator(
            repository, RecordingMonitoring(), FakeAlarmController(), backgroundScope,
        )
        coordinator.start()
        val viewModel = createViewModel(alarmSettingsRepository = repository, settingsCoordinator = coordinator)
        runCurrent()
        assertTrue(repository.readFailures > 0)

        // Exercise the state holder entry point too: disabled UI alone is insufficient.
        viewModel.onAlarmToggleClick()
        runCurrent()
        assertEquals(emptyList<Boolean>(), repository.writes)
        assertTrue(repository.isAlarmEnabled())
        assertTrue(viewModel.uiState.value.toggleContentDescriptionRes != R.string.enable_battery_alarm)
        assertTrue(viewModel.uiState.value.toggleContentDescriptionRes != R.string.disable_battery_alarm)
    }

    @Test
    fun `failed refresh invalidates stale Disable without stopping an active service`() = runTest {
        val repository = RecoveringSettingsRepository().apply { canRead = true }
        val controller = FakeAlarmController()
        val monitor = RecordingMonitoring()
        val coordinator = DomainBindingsModule.provideAlarmSettingsCoordinator(
            repository, monitor, controller, backgroundScope,
        )
        coordinator.start()
        val viewModel = createViewModel(alarmSettingsRepository = repository, settingsCoordinator = coordinator)
        runCurrent()
        coordinator.onMonitoringPromotionResult(
            requireNotNull(monitor.attemptId), serviceId = "service", promoted = true,
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.isEnabled)

        repository.canRead = false
        runCurrent()
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
        assertFalse(viewModel.uiState.value.isProtectionSettingKnown)
        viewModel.onAlarmToggleClick(expectedEnabled = true)
        runCurrent()
        assertTrue(repository.writes.isEmpty())
        assertTrue(controller.stoppedReasons.isEmpty())

        repository.canRead = true
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(viewModel.uiState.value.isProtectionSettingKnown)
        assertTrue(viewModel.uiState.value.isEnabled)
        assertEquals(MonitoringStatus.Active, viewModel.uiState.value.monitoringStatus)
    }

    @Test
    fun `initial state uses stored alarm enabled flag`() = runTest {
        val viewModel = createViewModel(
            alarmSettingsRepository = FakeAlarmSettingsRepository(enabled = true),
        )

        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `shows onboarding privacy sheet when consent decision is missing`() = runTest {
        val viewModel = createViewModel()

        advanceUntilIdle()

        assertEquals(PrivacySheetMode.ONBOARDING, viewModel.uiState.value.privacySheetMode)
        assertFalse(viewModel.uiState.value.decisionRecorded)
    }

    @Test
    fun `does not show onboarding when consent decision already recorded`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository(
            PrivacyConsent(
                analyticsEnabled = true,
                crashlyticsEnabled = false,
                decisionRecorded = true,
                consentTextVersion = PrivacyConsent.CONSENT_TEXT_VERSION,
            ),
        )
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()

        assertNull(viewModel.uiState.value.privacySheetMode)
        assertTrue(viewModel.uiState.value.decisionRecorded)
        assertTrue(viewModel.uiState.value.analyticsEnabled)
        assertFalse(viewModel.uiState.value.crashlyticsEnabled)
    }

    @Test
    fun `stale consent text version requires a renewed decision`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository(
            PrivacyConsent(
                analyticsEnabled = true,
                crashlyticsEnabled = true,
                decisionRecorded = true,
                consentTextVersion = "1",
            ),
        )
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()

        assertEquals(PrivacySheetMode.ONBOARDING, viewModel.uiState.value.privacySheetMode)
        assertFalse(viewModel.uiState.value.decisionRecorded)
    }

    @Test
    fun `allow both persists consent and closes onboarding`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository()
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()
        viewModel.onAllowBothPrivacy()
        advanceUntilIdle()

        assertTrue(privacyRepo.current.decisionRecorded)
        assertTrue(privacyRepo.current.analyticsEnabled)
        assertTrue(privacyRepo.current.crashlyticsEnabled)
        assertNull(viewModel.uiState.value.privacySheetMode)
    }

    @Test
    fun `decline both persists disabled consent and closes onboarding`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository()
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()
        viewModel.onDeclineBothPrivacy()
        advanceUntilIdle()

        assertTrue(privacyRepo.current.decisionRecorded)
        assertFalse(privacyRepo.current.analyticsEnabled)
        assertFalse(privacyRepo.current.crashlyticsEnabled)
        assertNull(viewModel.uiState.value.privacySheetMode)
    }

    @Test
    fun `dismiss without decision preserves disabled consent and hides sheet for session`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository()
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()
        viewModel.onPrivacySheetDismiss()
        advanceUntilIdle()

        assertFalse(privacyRepo.current.decisionRecorded)
        assertNull(viewModel.uiState.value.privacySheetMode)
        assertFalse(privacyRepo.current.analyticsEnabled)
        assertFalse(privacyRepo.current.crashlyticsEnabled)
    }

    @Test
    fun `settings toggles persist immediately and keep settings sheet open`() = runTest {
        val privacyRepo = InMemoryPrivacyConsentRepository(
            PrivacyConsent(
                decisionRecorded = true,
                consentTextVersion = PrivacyConsent.CONSENT_TEXT_VERSION,
            ),
        )
        val viewModel = createViewModel(privacyConsentRepository = privacyRepo)

        advanceUntilIdle()
        viewModel.onPrivacyDiagnosticsClick()
        advanceUntilIdle()
        viewModel.onAnalyticsConsentChange(true)
        advanceUntilIdle()

        assertEquals(PrivacySheetMode.SETTINGS, viewModel.uiState.value.privacySheetMode)
        assertTrue(privacyRepo.current.analyticsEnabled)
        assertTrue(viewModel.uiState.value.analyticsEnabled)
    }

    @Test
    fun `late Enable action does not disable already enabled protection`() = runTest {
        val repository = FakeAlarmSettingsRepository(enabled = true)
        val analytics = FakeAppAnalytics()
        val viewModel = createViewModel(alarmSettingsRepository = repository, analytics = analytics)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isEnabled)

        viewModel.onAlarmToggleClick(expectedEnabled = false)
        advanceUntilIdle()

        assertTrue(repository.isAlarmEnabled())
        assertTrue(analytics.alarmToggled.isEmpty())
    }

    @Test
    fun `when alarm is disabled, then toggle stores enabled flag and updates state`() = runTest {
        val repository = FakeAlarmSettingsRepository(enabled = false)
        val viewModel = createViewModel(alarmSettingsRepository = repository)

        advanceUntilIdle()
        viewModel.onAlarmToggleClick()
        // The coordinator owns a background subscription; drain it at current virtual time.
        runCurrent()

        assertTrue(repository.isAlarmEnabled())
        assertTrue(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `when alarm is enabled, then toggle stores disabled flag and updates state`() = runTest {
        val repository = FakeAlarmSettingsRepository(enabled = true)
        val viewModel = createViewModel(alarmSettingsRepository = repository)

        advanceUntilIdle()
        viewModel.onAlarmToggleClick()
        // The coordinator owns a background subscription; drain it at current virtual time.
        runCurrent()

        assertFalse(repository.isAlarmEnabled())
        assertFalse(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `when toggle is clicked, then state updates from saved value emitted by repository`() = runTest {
        val repository = FakeAlarmSettingsRepository(
            enabled = false,
            valueSavedAfterSet = false,
        )
        val viewModel = createViewModel(alarmSettingsRepository = repository)

        advanceUntilIdle()
        viewModel.onAlarmToggleClick()
        advanceUntilIdle()

        assertFalse(repository.isAlarmEnabled())
        assertFalse(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `when toggle save fails, then persisted state is kept and failure side effect is emitted`() =
        runTest {
            val repository = FakeAlarmSettingsRepository(
                enabled = false,
                exceptionOnSet = IllegalStateException("Write failed"),
            )
            val viewModel = createViewModel(alarmSettingsRepository = repository)
            val sideEffects = mutableListOf<MainSideEffect>()
            val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.sideEffects
                    .take(1)
                    .toList(sideEffects)
            }

            advanceUntilIdle()
            viewModel.onAlarmToggleClick()
            advanceUntilIdle()

            collectJob.join()
            assertFalse(repository.isAlarmEnabled())
            assertFalse(viewModel.uiState.value.isEnabled)
            assertEquals(
                listOf(MainSideEffect.ShowAlarmSettingsChangeFailed),
                sideEffects,
            )
        }

    @Test
    fun `when toggle save is cancelled, then it is not handled as failure`() = runTest {
        val repository = FakeAlarmSettingsRepository(
            enabled = false,
            exceptionOnSet = CancellationException("Save cancelled"),
        )
        val viewModel = createViewModel(alarmSettingsRepository = repository)
        val sideEffects = mutableListOf<MainSideEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.sideEffects.toCollection(sideEffects)
        }

        advanceUntilIdle()
        viewModel.onAlarmToggleClick()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isEnabled)
        assertEquals(emptyList<MainSideEffect>(), sideEffects)
    }

    @Test
    fun `initial state is disabled when stored flag is disabled`() = runTest {
        val viewModel = createViewModel(
            alarmSettingsRepository = FakeAlarmSettingsRepository(enabled = false),
        )

        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `is alarm active returns true when alarm is active`() = runTest {
        val viewModel = createViewModel(
            alarmController = FakeAlarmController(
                initialState = AlarmState.Active(AlarmStartReason.SystemLowBattery),
            ),
        )

        assertTrue(viewModel.isAlarmActive())
    }

    @Test
    fun `is alarm active returns false when alarm is idle`() = runTest {
        val viewModel = createViewModel(
            alarmController = FakeAlarmController(initialState = AlarmState.Idle),
        )

        assertFalse(viewModel.isAlarmActive())
    }

    @Test
    fun `test alarm uses shared trigger after delay without changing main screen state`() = runTest {
        val alarmController = FakeAlarmController()
        val viewModel = createViewModel(
            alarmSettingsRepository = FakeAlarmSettingsRepository(enabled = false),
            alarmController = alarmController,
        )

        advanceUntilIdle()
        viewModel.onTestAlarmClick()
        runCurrent() // Combined feature states are delivered via Flow.

        assertTrue(viewModel.uiState.value.isTestAlarmPending)
        assertEquals(BatteryLowAlarmHandler.TEST_ALARM_DELAY_SECONDS, viewModel.uiState.value.testAlarmSecondsRemaining)
        assertEquals(emptyList<AlarmStartReason>(), alarmController.startedReasons)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_DELAY_MS)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isTestAlarmPending)
        assertEquals(null, viewModel.uiState.value.testAlarmSecondsRemaining)
        assertEquals(listOf(AlarmStartReason.TestAlarmFlow), alarmController.startedReasons)
    }

    @Test
    fun `test alarm countdown updates once per second while pending`() = runTest {
        val viewModel = createViewModel()

        advanceUntilIdle()
        viewModel.onTestAlarmClick()
        runCurrent() // Combined feature states are delivered via Flow.

        assertEquals(4, viewModel.uiState.value.testAlarmSecondsRemaining)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_TICK_MS)
        runCurrent()
        assertEquals(3, viewModel.uiState.value.testAlarmSecondsRemaining)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_TICK_MS)
        runCurrent()
        assertEquals(2, viewModel.uiState.value.testAlarmSecondsRemaining)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_TICK_MS)
        runCurrent()
        assertEquals(1, viewModel.uiState.value.testAlarmSecondsRemaining)
    }

    @Test
    fun `test alarm finish preserves alarm enabled state changed while pending`() = runTest {
        val repository = FakeAlarmSettingsRepository(enabled = false)
        val viewModel = createViewModel(alarmSettingsRepository = repository)

        advanceUntilIdle()
        viewModel.onTestAlarmClick()
        runCurrent() // Combined feature states are delivered via Flow.
        assertTrue(viewModel.uiState.value.isTestAlarmPending)
        assertEquals(BatteryLowAlarmHandler.TEST_ALARM_DELAY_SECONDS, viewModel.uiState.value.testAlarmSecondsRemaining)

        viewModel.onAlarmToggleClick()
        runCurrent()
        assertTrue(viewModel.uiState.value.isEnabled)
        assertEquals(BatteryLowAlarmHandler.TEST_ALARM_DELAY_SECONDS, viewModel.uiState.value.testAlarmSecondsRemaining)

        advanceTimeBy(BatteryLowAlarmHandler.TEST_ALARM_DELAY_MS)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isTestAlarmPending)
        assertEquals(null, viewModel.uiState.value.testAlarmSecondsRemaining)
        assertTrue(viewModel.uiState.value.isEnabled)
    }

    @Test
    fun `when update is available, then pending update is set on ui state`() = runTest {
        val viewModel = createViewModel(
            checkForAppUpdate = availableUpdateChecker(),
        )

        advanceUntilIdle()

        assertEquals(
            AppUpdateUiModel(
                versionName = "1.1.0",
                releaseNotes = "Notes",
                releasePageUrl = "https://github.com/example/repo/releases/tag/v1.1.0",
            ),
            viewModel.uiState.value.pendingUpdate,
        )
    }

    @Test
    fun `when update is clicked, then opener receives release url and pending update is cleared`() = runTest {
        val opener = FakeUpdateOpener()
        val viewModel = createViewModel(
            checkForAppUpdate = availableUpdateChecker(),
            updateOpener = opener,
        )
        advanceUntilIdle()

        viewModel.onUpdateClick()
        runCurrent()

        assertEquals(
            listOf("https://github.com/example/repo/releases/tag/v1.1.0"),
            opener.openedUrls,
        )
        assertNull(viewModel.uiState.value.pendingUpdate)
    }

    @Test
    fun `when alarm is active, then update button is not shown`() = runTest {
        val store = InMemoryUpdateCheckAttemptStore()
        val viewModel = createViewModel(
            alarmController = FakeAlarmController(
                initialState = AlarmState.Active(AlarmStartReason.SystemLowBattery),
            ),
            checkForAppUpdate = availableUpdateChecker(),
            updateCheckAttemptStore = store,
        )

        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingUpdate)
    }

    @Test
    fun `when checker returns stored pending update, then it is shown again`() = runTest {
        val store = InMemoryUpdateCheckAttemptStore(
            lastCheckAttemptAtMillis = 500L,
            pendingUpdate = AppUpdate(
                versionName = "1.1.0",
                releaseNotes = "Notes",
                releasePageUrl = "https://github.com/example/repo/releases/tag/v1.1.0",
            ),
        )
        val viewModel = createViewModel(
            checkForAppUpdate = pendingWithinIntervalChecker(store),
            updateCheckAttemptStore = store,
        )

        advanceUntilIdle()

        assertEquals(
            AppUpdateUiModel(
                versionName = "1.1.0",
                releaseNotes = "Notes",
                releasePageUrl = "https://github.com/example/repo/releases/tag/v1.1.0",
            ),
            viewModel.uiState.value.pendingUpdate,
        )
    }

    @Test
    fun `when update is clicked, then persisted pending update is cleared`() = runTest {
        val store = InMemoryUpdateCheckAttemptStore(
            pendingUpdate = AppUpdate(
                versionName = "1.1.0",
                releaseNotes = "Notes",
                releasePageUrl = "https://github.com/example/repo/releases/tag/v1.1.0",
            ),
        )
        val viewModel = createViewModel(
            checkForAppUpdate = availableUpdateChecker(),
            updateCheckAttemptStore = store,
        )
        advanceUntilIdle()

        viewModel.onUpdateClick()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.pendingUpdate)
        assertNull(store.pendingUpdate)
    }
}

private class InMemoryUpdateCheckAttemptStore(
    var lastCheckAttemptAtMillis: Long? = null,
    var pendingUpdate: AppUpdate? = null,
) : UpdateCheckAttemptStore {
    override suspend fun getLastCheckAttemptAtMillis(): Long? = lastCheckAttemptAtMillis

    override suspend fun setLastCheckAttemptAtMillis(epochMillis: Long) {
        lastCheckAttemptAtMillis = epochMillis
    }

    override suspend fun getPendingUpdate(): AppUpdate? = pendingUpdate

    override suspend fun setPendingUpdate(update: AppUpdate) {
        pendingUpdate = update
    }

    override suspend fun clearPendingUpdate() {
        pendingUpdate = null
    }
}

private class FakeUpdateOpener : UpdateOpener {
    val openedUrls = mutableListOf<String>()

    override fun openReleasePage(url: String) {
        openedUrls += url
    }
}

private class FakeAlarmSettingsRepository(
    enabled: Boolean,
    private val valueSavedAfterSet: Boolean? = null,
    private val exceptionOnSet: Exception? = null,
) : AlarmSettingsRepository {
    private val alarmEnabledFlow = MutableStateFlow(enabled)

    override val alarmEnabled: Flow<Boolean> = alarmEnabledFlow.asStateFlow()

    override suspend fun isAlarmEnabled(): Boolean {
        return alarmEnabledFlow.value
    }

    override suspend fun setAlarmEnabled(enabled: Boolean) {
        exceptionOnSet?.let { throw it }
        alarmEnabledFlow.value = valueSavedAfterSet ?: enabled
    }

    override suspend fun toggleAlarmEnabled() {
        setAlarmEnabled(!isAlarmEnabled())
    }
}

private class RecoveringSettingsRepository : AlarmSettingsRepository {
    private val persisted = MutableStateFlow(true)
    private val readable = MutableStateFlow(false)
    var canRead: Boolean
        get() = readable.value
        set(value) { readable.value = value }
    var readFailures = 0
    val writes = mutableListOf<Boolean>()

    override val alarmEnabled: Flow<Boolean> = combine(persisted, readable) { enabled, readable ->
        if (!readable) {
            readFailures++
            throw IOException("Injected settings read failure")
        }
        enabled
    }

    // Writes are available even if this observer's read has failed.
    override suspend fun isAlarmEnabled() = persisted.value
    override suspend fun setAlarmEnabled(enabled: Boolean) {
        writes += enabled
        persisted.value = enabled
    }
    override suspend fun toggleAlarmEnabled() = setAlarmEnabled(!persisted.value)
}

private class RecordingMonitoring : BatteryLowMonitoring {
    var attemptId: String? = null
    override fun setEnabled(enabled: Boolean, attemptId: String?): Boolean {
        this.attemptId = attemptId
        return true
    }
    override fun onStickyMonitoringReconciled() = Unit
}

private class FakeAlarmController(
    initialState: AlarmState = AlarmState.Idle,
    private val startException: Exception? = null,
) : AlarmController {
    override var state: AlarmState = initialState
        private set

    val startedReasons = mutableListOf<AlarmStartReason>()
    val stoppedReasons = mutableListOf<AlarmStopReason>()

    override suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult {
        startException?.let { throw it }
        startedReasons += reason

        val activeState = state as? AlarmState.Active
        if (activeState != null) {
            return AlarmStartResult.AlreadyActive(activeState)
        }

        val newState = AlarmState.Active(reason)
        state = newState
        return AlarmStartResult.Started(newState)
    }

    override fun stopAlarm(reason: AlarmStopReason): AlarmStopResult {
        stoppedReasons += reason

        val activeState = state as? AlarmState.Active ?: return AlarmStopResult.AlreadyIdle
        state = AlarmState.Idle
        return AlarmStopResult.Stopped(
            previousState = activeState,
            reason = reason,
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val testDispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(testDispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}
