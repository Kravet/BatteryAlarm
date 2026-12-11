package com.example.batteryalarm.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultAlarmSettingsCoordinatorTest {
    @Test
    fun `monitoring status follows service lifecycle independently of saved setting`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        assertEquals(MonitoringStatus.Checking, coordinator.monitoringStatus.value)
        coordinator.start()
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        coordinator.onMonitoringPromotionResult(false)
        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)
        assertEquals(true, repository.isAlarmEnabled())
        coordinator.retryDeferredStart()
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        coordinator.onMonitoringPromotionResult(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
        coordinator.onMonitoringServiceStopped()
        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)

        repository.setAlarmEnabled(false)
        assertEquals(MonitoringStatus.Disabled, coordinator.monitoringStatus.value)
        assertEquals(false, repository.isAlarmEnabled())
    }

    @Test
    fun `late stop from previous service does not overwrite a newer start`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        coordinator.onMonitoringPromotionResult(true)
        repository.setAlarmEnabled(false)
        repository.setAlarmEnabled(true)
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)

        coordinator.onMonitoringServiceStopped()
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        coordinator.onMonitoringPromotionResult(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

    @Test
    fun `late promotion denial from previous start does not mask a successful reenable`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        val previousService = MonitoringServiceCallbacks(coordinator, monitoring, startIndex = 0)
        repository.setAlarmEnabled(false)
        repository.setAlarmEnabled(true)
        val currentService = MonitoringServiceCallbacks(coordinator, monitoring, startIndex = 1)
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)

        previousService.promoted(false)
        currentService.promoted(true)

        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

    @Test
    fun `late stop from a previous service does not hide active monitoring`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        val previousService = MonitoringServiceCallbacks(coordinator, monitoring, startIndex = 0)
        previousService.promoted(true)
        repository.setAlarmEnabled(false)
        repository.setAlarmEnabled(true)
        val currentService = MonitoringServiceCallbacks(coordinator, monitoring, startIndex = 1)
        currentService.promoted(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)

        previousService.stopped()

        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

    @Test
    fun `sticky service promoted before settings load is recognized when monitoring is enabled`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring(allowed = false)
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        val stickyService = MonitoringServiceCallbacks(coordinator)

        stickyService.promoted(true)
        assertEquals(MonitoringStatus.Checking, coordinator.monitoringStatus.value)
        coordinator.start()

        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
        assertEquals(emptyList<Boolean>(), monitoring.enabledValues)
        stickyService.stopped()
        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)
    }

    @Test
    fun `sticky restart denial does not consume a pending explicit start`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        val stickyService = MonitoringServiceCallbacks(coordinator)
        val explicitService = MonitoringServiceCallbacks(coordinator, monitoring, startIndex = 0)
        stickyService.promoted(false)

        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        explicitService.promoted(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

    @Test
    fun `denied initial start retries once when user returns with setting still enabled`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring(allowed = false)
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        assertEquals(true, repository.isAlarmEnabled())
        monitoring.allowed = true
        coordinator.retryDeferredStart()
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true), monitoring.enabledValues)

        repository.setAlarmEnabled(false)
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true, false), monitoring.enabledValues)
    }

    @Test
    fun `disabling the alarm cancels a deferred start`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring(allowed = false)
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        repository.setAlarmEnabled(false)
        monitoring.allowed = true
        coordinator.retryDeferredStart()

        assertEquals(listOf(true, false), monitoring.enabledValues)
    }

    @Test
    fun `promotion denial waits for resume and a later success cancels any pending retry`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        coordinator.start()
        coordinator.onMonitoringPromotionResult(false)
        assertEquals(listOf(true), monitoring.enabledValues)
        assertEquals(true, repository.isAlarmEnabled())
        coordinator.retryDeferredStart()
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true), monitoring.enabledValues)
        coordinator.onMonitoringPromotionResult(true)
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true), monitoring.enabledValues)
        repository.setAlarmEnabled(false)
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true, false), monitoring.enabledValues)
    }

    @Test
    fun `late promotion denial after disable does not restore monitoring`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        repository.setAlarmEnabled(false)
        coordinator.onMonitoringPromotionResult(false)
        coordinator.retryDeferredStart()

        assertEquals(listOf(true, false), monitoring.enabledValues)
    }

    @Test
    fun `resume before promotion denial is retained for one foreground retry`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        coordinator.retryDeferredStart()
        coordinator.onMonitoringPromotionResult(false)
        coordinator.onMonitoringPromotionResult(false)

        assertEquals(listOf(true, true), monitoring.enabledValues)
    }

    @Test
    fun `initial enabled setting starts battery low monitoring`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val alarmController = FakeAlarmController()
        val coordinator = DefaultAlarmSettingsCoordinator(
            alarmSettingsRepository = repository,
            batteryLowMonitoring = monitoring,
            alarmController = alarmController,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        advanceUntilIdle()

        assertEquals(listOf(true), monitoring.enabledValues)
        assertEquals(emptyList<AlarmStopReason>(), alarmController.stopReasons)
    }

    @Test
    fun `initial disabled setting stops monitoring and alarm`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = false)
        val monitoring = FakeBatteryLowMonitoring()
        val alarmController = FakeAlarmController()
        val coordinator = DefaultAlarmSettingsCoordinator(
            alarmSettingsRepository = repository,
            batteryLowMonitoring = monitoring,
            alarmController = alarmController,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        advanceUntilIdle()

        assertEquals(listOf(false), monitoring.enabledValues)
        assertEquals(listOf(AlarmStopReason.SettingsDisabled), alarmController.stopReasons)
    }

    @Test
    fun `setting change from enabled to disabled stops monitoring and alarm`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val alarmController = FakeAlarmController()
        val coordinator = DefaultAlarmSettingsCoordinator(
            alarmSettingsRepository = repository,
            batteryLowMonitoring = monitoring,
            alarmController = alarmController,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        advanceUntilIdle()
        repository.setAlarmEnabled(false)
        advanceUntilIdle()

        assertEquals(listOf(true, false), monitoring.enabledValues)
        assertEquals(listOf(AlarmStopReason.SettingsDisabled), alarmController.stopReasons)
    }

    @Test
    fun `start is idempotent and does not create duplicate collectors`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val alarmController = FakeAlarmController()
        val coordinator = DefaultAlarmSettingsCoordinator(
            alarmSettingsRepository = repository,
            batteryLowMonitoring = monitoring,
            alarmController = alarmController,
            scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        coordinator.start()
        advanceUntilIdle()
        repository.setAlarmEnabled(false)
        advanceUntilIdle()

        assertEquals(listOf(true, false), monitoring.enabledValues)
        assertEquals(listOf(AlarmStopReason.SettingsDisabled), alarmController.stopReasons)
    }
}

private class MonitoringServiceCallbacks(
    private val coordinator: AlarmSettingsCoordinator,
    monitoring: FakeBatteryLowMonitoring? = null,
    startIndex: Int = 0,
) {
    init {
        if (monitoring != null) {
            check(monitoring.enabledValues.count { it } > startIndex) { "Start was not requested" }
        }
    }

    fun promoted(success: Boolean) = coordinator.onMonitoringPromotionResult(success)

    fun stopped() = coordinator.onMonitoringServiceStopped()
}

private class CoordinatorFakeAlarmSettingsRepository(
    enabled: Boolean,
) : AlarmSettingsRepository {
    private val alarmEnabledFlow = MutableStateFlow(enabled)

    override val alarmEnabled: Flow<Boolean> = alarmEnabledFlow.asStateFlow()

    override suspend fun isAlarmEnabled(): Boolean = alarmEnabledFlow.value

    override suspend fun setAlarmEnabled(enabled: Boolean) {
        alarmEnabledFlow.value = enabled
    }

    override suspend fun toggleAlarmEnabled() {
        setAlarmEnabled(!isAlarmEnabled())
    }
}

private class FakeBatteryLowMonitoring(var allowed: Boolean = true) : BatteryLowMonitoring {
    val enabledValues = mutableListOf<Boolean>()

    override fun setEnabled(enabled: Boolean): Boolean {
        enabledValues += enabled
        return allowed
    }
}

private class FakeAlarmController : AlarmController {
    override val state: AlarmState = AlarmState.Idle
    val stopReasons = mutableListOf<AlarmStopReason>()

    override suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult {
        return AlarmStartResult.Started(AlarmState.Active(reason))
    }

    override fun stopAlarm(reason: AlarmStopReason): AlarmStopResult {
        stopReasons += reason
        return AlarmStopResult.AlreadyIdle
    }
}
