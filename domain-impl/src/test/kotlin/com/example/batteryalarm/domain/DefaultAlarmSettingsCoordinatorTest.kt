package com.example.batteryalarm.domain

import java.util.UUID
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultAlarmSettingsCoordinatorTest {
    @Test
    fun `transient settings read failure recovers monitoring in the same process`() = runTest {
        var reads = 0
        val saved = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val repository = object : AlarmSettingsRepository by saved {
            override val alarmEnabled = flow {
                if (++reads == 1) throw IOException("temporary settings read failure")
                emit(true)
            }
        }
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        assertEquals(1, reads)
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, reads)
        monitoring.latestService(coordinator).promoted(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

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
        monitoring.latestService(coordinator).promoted(false)
        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)
        assertEquals(true, repository.isAlarmEnabled())
        coordinator.retryDeferredStart()
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        val activeService = monitoring.latestService(coordinator)
        activeService.promoted(true)
        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
        activeService.stopped()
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
        val previousService = monitoring.latestService(coordinator)
        previousService.promoted(true)
        repository.setAlarmEnabled(false)
        repository.setAlarmEnabled(true)
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)

        previousService.stopped()
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)
        monitoring.latestService(coordinator).promoted(true)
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
        assertEquals(true, monitoring.stickyMonitoringReconciled)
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
    fun `sticky service can become active after an explicit request is rejected at the caller`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring(allowed = false)
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )

        coordinator.start()
        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)

        MonitoringServiceCallbacks(coordinator).promoted(true)

        assertEquals(MonitoringStatus.Active, coordinator.monitoringStatus.value)
    }

    @Test
    fun `sticky success cannot mask explicit promotion denial in the same service`() = runTest {
        val repository = CoordinatorFakeAlarmSettingsRepository(enabled = true)
        val monitoring = FakeBatteryLowMonitoring()
        val coordinator = DefaultAlarmSettingsCoordinator(
            repository, monitoring, FakeAlarmController(),
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        coordinator.start()
        val serviceId = UUID.randomUUID().toString()
        MonitoringServiceCallbacks(coordinator, serviceId = serviceId).promoted(true)
        assertEquals(MonitoringStatus.Starting, coordinator.monitoringStatus.value)

        // A service-side denial unregisters the receiver before the instance stops.
        MonitoringServiceCallbacks(coordinator, monitoring, serviceId = serviceId).promoted(false)

        assertEquals(MonitoringStatus.Deferred, coordinator.monitoringStatus.value)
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
        monitoring.latestService(coordinator).promoted(false)
        assertEquals(listOf(true), monitoring.enabledValues)
        assertEquals(true, repository.isAlarmEnabled())
        coordinator.retryDeferredStart()
        coordinator.retryDeferredStart()
        assertEquals(listOf(true, true), monitoring.enabledValues)
        monitoring.latestService(coordinator).promoted(true)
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
        monitoring.latestService(coordinator).promoted(false)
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
        monitoring.latestService(coordinator).promoted(false)
        monitoring.latestService(coordinator).promoted(false)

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
    private val serviceId: String = UUID.randomUUID().toString(),
) {
    private val attemptId = monitoring?.startAttempts?.get(startIndex)

    fun promoted(success: Boolean) = coordinator.onMonitoringPromotionResult(attemptId, serviceId, success)

    fun stopped() = coordinator.onMonitoringServiceStopped(serviceId)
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
    val startAttempts = mutableListOf<String>()
    var stickyMonitoringReconciled = false
        private set

    override fun setEnabled(enabled: Boolean, attemptId: String?): Boolean {
        enabledValues += enabled
        if (enabled) startAttempts += requireNotNull(attemptId)
        return allowed
    }

    override fun onStickyMonitoringReconciled() {
        stickyMonitoringReconciled = true
    }

    fun latestService(coordinator: AlarmSettingsCoordinator) =
        MonitoringServiceCallbacks(coordinator, this, startIndex = startAttempts.lastIndex)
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
