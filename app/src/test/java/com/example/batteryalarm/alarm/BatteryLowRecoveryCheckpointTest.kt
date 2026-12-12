package com.example.batteryalarm.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatteryLowRecoveryCheckpointTest {
    @get:Rule val folder = TemporaryFolder()

    private fun process(boot: Int = 17) =
        BatteryLowRecoveryCheckpoint({ folder.root.resolve("checkpoint") }, { boot })
            .apply { setMonitoringRequested(true) }

    @Test fun deliveredEpisodeIsNotReplayedInAnotherProcess() {
        val first = process()
        first.onBatteryOkay()
        val second = process()
        val episode = requireNotNull(second.beginSnapshotLow())
        second.markDelivered(episode)
        assertNull(second.beginLiveLow())
        assertNull(process().beginSnapshotLow())
    }

    @Test fun chargingKeepsUnacknowledgedEpisodeEligibleAfterUnplug() {
        val first = process()
        assertNotNull(first.beginLiveLow())
        first.onPowerConnected()
        assertNotNull(process().beginSnapshotLow())
    }

    @Test fun chargingDoesNotReopenAnAcknowledgedLowEpisode() {
        val state = process()
        state.markDelivered(requireNotNull(state.beginLiveLow()))
        state.onPowerConnected()
        assertNull(process().beginSnapshotLow())
        assertNull(state.beginLiveLow())
    }

    @Test fun healthyBatteryReopensDeliveryAfterAnEpisode() {
        val state = process()
        val episode = requireNotNull(state.beginLiveLow())
        state.markDelivered(episode)
        state.onBatteryOkay()
        assertNotNull(state.beginLiveLow())
    }

    @Test fun storageFailureRefusesSnapshotButDoesNotSuppressLiveLow() {
        val path = folder.root.resolve("checkpoint")
        path.mkdir()
        path.resolve("cannot-replace-nonempty-directory").createNewFile()
        val failures = mutableListOf<Exception>()
        val state = BatteryLowRecoveryCheckpoint({ path }, { 17 }, failures::add)
        state.setMonitoringRequested(true)
        state.onBatteryOkay()
        assertNull(state.beginSnapshotLow())
        assertNotNull(state.beginLiveLow())
        assertTrue(failures.isNotEmpty())
    }

    @Test fun unknownBootPreventsSnapshotReplay() {
        assertNull(process(-1).beginSnapshotLow())
    }

    @Test fun oldBootDoesNotCarryPendingEpisodeForward() {
        val before = process().beginSnapshotLow()
        val after = process(18).beginSnapshotLow()
        assertNotNull(after)
        assertTrue(before != after)
    }

    @Test fun disabledSessionCannotReplayPendingEpisode() {
        val state = process()
        assertNotNull(state.beginSnapshotLow())
        state.setMonitoringRequested(false)
        assertNull(process().beginSnapshotLow())
        state.prepareEnable()
        state.setMonitoringRequested(true)
        assertNotNull(state.beginSnapshotLow())
    }

    @Test fun lowAtFirstSnapshotSurvivesProcessDeathBeforeDelivery() {
        val first = process().beginSnapshotLow()
        assertNotNull(first)
        val restarted = process()
        assertEquals(first, restarted.beginSnapshotLow())
        restarted.markDelivered(requireNotNull(first))
        assertNull(process().beginSnapshotLow())
    }

    @Test fun failedDeliveryCanReuseEpisodeOnLaterTriggerInSameProcess() {
        val state = process()
        val episode = requireNotNull(state.beginSnapshotLow())
        assertNull(state.beginSnapshotLow())
        state.releaseUndelivered(episode)
        assertEquals(episode, state.beginSnapshotLow())
    }

    @Test fun oldDeliveryCannotAcknowledgeASecondEpisodeAfterCharging() {
        val state = process()
        val first = requireNotNull(state.beginLiveLow())
        state.onPowerConnected()
        val second = requireNotNull(state.beginLiveLow())
        state.markDelivered(first)
        assertEquals(second, process().beginSnapshotLow())
    }
}
