package com.example.batteryalarm.alarm

import android.content.Context
import android.util.Log
import com.example.batteryalarm.di.ApplicationScope
import com.example.batteryalarm.domain.AlarmController
import com.example.batteryalarm.domain.AlarmStartReason
import com.example.batteryalarm.domain.AlarmStartResult
import com.example.batteryalarm.domain.AlarmStopReason
import com.example.batteryalarm.domain.AlarmStopResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

@Singleton
class BatteryLowAlarmHandler @Inject constructor(
    private val alarmController: AlarmController,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    // Record broadcast order before dispatching to the shared IO scope.
    private val batteryEventsLock = Any()
    private val pendingLows = mutableMapOf<Job, String?>()
    private var latestPowerConnection: Job? = null

    fun handleBatteryLow(context: Context, episode: String? = null, onFinished: () -> Unit) {
        Log.d(TAG, "Handling battery low event")
        val checkpoint = episode?.let { BatteryLowRecoveryCheckpoint.get(context) }
        var delivered = false
        val job = synchronized(batteryEventsLock) {
            val precedingPowerConnection = latestPowerConnection
            scope.launch(start = CoroutineStart.LAZY) {
                runAlarmEvent(
                    onFailure = { exception ->
                        Log.e(TAG, "Failed to start low-battery alarm", exception)
                    },
                ) {
                    precedingPowerConnection?.join()
                    if (episode != null && checkpoint?.wasDismissed(episode) == true) return@runAlarmEvent
                    val result = triggerAlarm(AlarmStartReason.SystemLowBattery, episode)
                    delivered = when (result) {
                        is AlarmStartResult.Started -> true
                        is AlarmStartResult.AlreadyActive ->
                            result.state.startReason == AlarmStartReason.SystemLowBattery
                        else -> false
                    }
                    if (delivered && episode != null) {
                        if (result is AlarmStartResult.Started) {
                            checkpoint?.markStarted(episode)
                        } else {
                            // This event never started its own output; do not recover it.
                            checkpoint?.markDelivered(episode)
                        }
                    }
                }
            }.also { pendingLows[it] = episode }
        }
        // A superseded LOW can be canceled before its coroutine body ever runs.
        job.invokeOnCompletion {
            synchronized(batteryEventsLock) { pendingLows.remove(job) }
            if (!delivered && episode != null) checkpoint?.releaseUndelivered(episode)
            onFinished()
        }
        job.start()
    }

    /** Notification actions can arrive before the restored controller has started. */
    internal fun recordDismissal(
        context: Context,
        result: AlarmStopResult,
        notificationId: String? = null,
    ): Job? {
        val early = result == AlarmStopResult.Superseded && notificationId != null
        val episode = (if (early) notificationId else result.dismissedLowEpisode()) ?: return null
        return scope.launch {
            val checkpoint = BatteryLowRecoveryCheckpoint.get(context)
            if (!checkpoint.markDelivered(episode) || !early) return@launch
            // A matching start might be waiting for settings, or might already have
            // crossed into output startup. Never cancel or stop a different episode.
            val matching = synchronized(batteryEventsLock) {
                pendingLows.filterValues { it == episode }.keys.toList()
            }
            matching.forEach { it.cancel() }
            matching.joinAll()
            runAlarmEvent(onFailure = { Log.e(TAG, "Failed to stop restored alarm", it) }) {
                alarmController.stopAlarm(AlarmStopReason.UserDismissed, episode)
            }
        }
    }

    fun handlePowerConnected(onFinished: () -> Unit) {
        Log.d(TAG, "Handling power connected event")
        val (job, olderLows) = synchronized(batteryEventsLock) {
            val precedingPowerConnection = latestPowerConnection
            val lows = pendingLows.keys.toList()
            val stop = scope.launch(start = CoroutineStart.LAZY) {
                runAlarmEvent(
                    onFailure = { exception ->
                        Log.e(TAG, "Failed to stop alarm after power connection", exception)
                    },
                ) {
                    precedingPowerConnection?.join()
                    // Even a LOW already starting on IO must finish before this stop.
                    lows.joinAll()
                    val result = alarmController.stopAlarm(AlarmStopReason.PowerConnected)
                    Log.d(TAG, "stopAlarm reason=PowerConnected result=$result")
                }
            }
            latestPowerConnection = stop
            stop to lows
        }
        job.invokeOnCompletion {
            synchronized(batteryEventsLock) {
                if (latestPowerConnection === job) latestPowerConnection = null
            }
            onFinished()
        }
        olderLows.forEach { it.cancel() }
        job.start()
    }

    fun handleTestAlarm(
        onTick: (secondsRemaining: Int) -> Unit = {},
        onFinished: () -> Unit = {},
        onFailed: () -> Unit = {},
    ) {
        scope.launch {
            try {
                for (secondsRemaining in TEST_ALARM_DELAY_SECONDS downTo 1) {
                    onTick(secondsRemaining)
                    delay(TEST_ALARM_TICK_MS)
                }
                triggerAlarm(AlarmStartReason.TestAlarmFlow)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                onFailed()
            } finally {
                onFinished()
            }
        }
    }

    private suspend fun triggerAlarm(reason: AlarmStartReason, alarmId: String? = null): AlarmStartResult {
        val result = if (alarmId == null) alarmController.startAlarm(reason) else alarmController.startAlarm(reason, alarmId)
        Log.d(TAG, "startAlarm reason=$reason result=$result")
        return result
    }

    companion object {
        const val TEST_ALARM_DELAY_SECONDS = 4
        const val TEST_ALARM_TICK_MS = 1_000L
        const val TEST_ALARM_DELAY_MS = TEST_ALARM_DELAY_SECONDS * TEST_ALARM_TICK_MS
        private const val TAG = "BatteryLowAlarmHandler"
    }
}

/**
 * Cancellation is propagated; operational failures are reported without crashing the app.
 * For work cancellable before it begins, attach completion to the Job instead.
 */
internal suspend fun runAlarmEvent(
    onFailure: (Exception) -> Unit,
    onFinished: () -> Unit = {},
    operation: suspend () -> Unit,
) {
    try {
        operation()
    } catch (exception: CancellationException) {
        throw exception
    } catch (exception: Exception) {
        onFailure(exception)
    } finally {
        onFinished()
    }
}

internal fun AlarmStopResult.dismissedLowEpisode(): String? {
    if (this !is AlarmStopResult.Stopped || reason != AlarmStopReason.UserDismissed) return null
    return previousState.alarmId.takeIf { previousState.startReason == AlarmStartReason.SystemLowBattery }
}
