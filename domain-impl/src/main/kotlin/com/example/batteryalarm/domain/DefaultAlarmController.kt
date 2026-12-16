package com.example.batteryalarm.domain

import kotlinx.coroutines.CancellationException

internal class DefaultAlarmController(
    private val settingsRepository: AlarmSettingsRepository,
    private val soundPlayer: AlarmSoundPlayer,
    private val vibrator: AlarmVibrator,
    private val notifier: AlarmNotifier,
) : AlarmController {
    // Output operations and state changes form one critical section.
    // No suspending call may execute while this monitor is held.
    private val lock = Any()
    private var stopGeneration: Long = 0L
    private var currentState: AlarmState = AlarmState.Idle

    override val state: AlarmState
        get() = synchronized(lock) { currentState }

    override suspend fun startAlarm(reason: AlarmStartReason): AlarmStartResult = start(reason, null).result.getOrThrow()

    override suspend fun startAlarm(reason: AlarmStartReason, alarmId: String): AlarmStartResult =
        start(reason, alarmId).result.getOrThrow()

    override suspend fun startAlarmWithOutcome(reason: AlarmStartReason, alarmId: String): AlarmStartOutcome =
        start(reason, alarmId)

    private suspend fun start(reason: AlarmStartReason, alarmId: String?): AlarmStartOutcome {
        // A stop that happens during the suspend check invalidates this older start request.
        val startingGeneration = synchronized(lock) { stopGeneration }
        // This is the only suspension point; never hold the monitor across it.
        if (reason != AlarmStartReason.TestAlarmFlow && !settingsRepository.isAlarmEnabled()) {
            return AlarmStartOutcome(Result.success(AlarmStartResult.Disabled))
        }

        return synchronized(lock) {
            if (startingGeneration != stopGeneration) {
                return@synchronized AlarmStartOutcome(Result.success(AlarmStartResult.Superseded))
            }
            val activeState = currentState as? AlarmState.Active
            if (activeState != null) {
                if (reason != AlarmStartReason.SystemLowBattery || activeState.startReason != AlarmStartReason.TestAlarmFlow) {
                    return@synchronized AlarmStartOutcome(Result.success(AlarmStartResult.AlreadyActive(activeState)))
                }
                // Output cleanup always clears the old state and attempts all channels.
                runCatching { stopAlarm(AlarmStopReason.ReplacedByRealAlarm) }
            }

            val replacedAlarm = activeState?.takeIf { currentState == AlarmState.Idle }
            val newState = AlarmState.Active(startReason = reason, alarmId = alarmId)
            var failure: Exception? = null
            fun startOutput(start: () -> Boolean, cleanUp: () -> Unit): Boolean {
                try {
                    if (start()) return true
                } catch (exception: Exception) {
                    failure = failure?.also {
                        if (it !== exception) it.addSuppressed(exception)
                    } ?: exception
                }
                runCatching(cleanUp)
                return false
            }

            val soundStarted = startOutput({ soundPlayer.startLooping(reason, alarmId) }, soundPlayer::stop)
            val vibrationStarted = startOutput({ vibrator.startLooping(reason, alarmId) }, vibrator::stop)
            val notificationStarted = startOutput({ notifier.showAlarmStarted(reason, alarmId) }, notifier::clearAlarm)
            if (!soundStarted && !vibrationStarted && !notificationStarted) {
                val exception = failure ?: IllegalStateException("No alarm output available")
                if (exception is CancellationException && replacedAlarm == null) throw exception
                return@synchronized AlarmStartOutcome(Result.failure(exception), replacedAlarm)
            }
            currentState = newState
            AlarmStartOutcome(Result.success(AlarmStartResult.Started(newState)), replacedAlarm)
        }
    }

    override fun stopAlarm(reason: AlarmStopReason): AlarmStopResult = stop(reason, null)

    override fun stopAlarm(reason: AlarmStopReason, expectedAlarmId: String): AlarmStopResult =
        stop(reason, expectedAlarmId)

    private fun stop(reason: AlarmStopReason, expectedAlarmId: String?): AlarmStopResult = synchronized(lock) {
        val activeState = currentState as? AlarmState.Active
        if (expectedAlarmId != null && activeState?.alarmId != expectedAlarmId) {
            return@synchronized AlarmStopResult.Superseded
        }
        // Invalidate pending start requests even if the alarm has not started yet.
        stopGeneration++
        if (activeState == null) return@synchronized AlarmStopResult.AlreadyIdle

        // A failing output must not prevent cleanup of the other outputs or state.
        try {
            soundPlayer.stop()
        } finally {
            try {
                vibrator.stop()
            } finally {
                try {
                    notifier.clearAlarm()
                } finally {
                    currentState = AlarmState.Idle
                }
            }
        }

        AlarmStopResult.Stopped(previousState = activeState, reason = reason)
    }
}
