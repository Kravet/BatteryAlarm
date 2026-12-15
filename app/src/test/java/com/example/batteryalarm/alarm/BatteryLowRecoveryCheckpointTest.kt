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

    @Test fun firstStartResumesOnlyOnceOnSameBootEvenWithDelayedBroadcasts() {
        val first = process()
        val episode = requireNotNull(first.beginLiveLow())
        first.markStarted(episode)
        assertNull(first.beginSnapshotLow())
        assertNull(first.beginLiveLow())

        val restarted = process()
        assertEquals(episode, restarted.beginSnapshotLow())
        assertNull(restarted.beginLiveLow())
        restarted.markStarted(episode)
        assertNull(process().beginSnapshotLow())
        assertNull(process().beginLiveLow())
    }

    @Test fun delayedBroadcastBeforeSnapshotClaimsTheSameSingleRecovery() {
        val first = process()
        val id = requireNotNull(first.beginSnapshotLow())
        first.markStarted(id)
        val restarted = process()
        assertEquals(id, restarted.beginLiveLow())
        assertNull(restarted.beginSnapshotLow())
        restarted.releaseUndelivered(id)
        assertNull(restarted.beginLiveLow())
        assertNull(process().beginSnapshotLow())
    }

    @Test fun dismissalCannotBeReopenedByLatePlaybackConfirmation() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markDelivered(id)
        first.markStarted(id)
        assertNull(process().beginSnapshotLow())
    }

    @Test fun chargingEndsStartedEpisodeEvenWhenObservedOnlyAfterRestart() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        process().onPowerConnected()
        assertNull(process().beginSnapshotLow())
        assertNull(process().beginLiveLow())
    }

    @Test fun healthyBatteryAndRebootCannotResumeOldPlayback() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        first.onBatteryOkay()
        val next = requireNotNull(first.beginLiveLow())
        assertTrue(next != id)
        first.markStarted(next)
        first.markDelivered(id)
        val afterReboot = requireNotNull(process(18).beginSnapshotLow())
        assertTrue(afterReboot != next)
    }

    @Test fun staleAcknowledgementCannotSilenceNewPlayback() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        first.onBatteryOkay()
        val next = requireNotNull(first.beginLiveLow())
        first.markStarted(next)
        first.markDelivered(id)
        assertEquals(next, process().beginSnapshotLow())
    }

    @Test fun failedConsumptionCannotTurnDelayedLiveLowIntoANewEpisode() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        val pending = folder.root.resolve("checkpoint.pending")
        check(pending.mkdir())
        check(pending.resolve("block-replace").createNewFile())

        val restarted = process()
        assertNull(restarted.beginSnapshotLow())
        assertNull(restarted.beginLiveLow())
    }

    @Test fun matchingDismissalBeforeRecoveryClaimBlocksPlayback() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        val restarted = process()
        restarted.markDelivered(id)
        assertNull(restarted.beginSnapshotLow())
        assertNull(restarted.beginLiveLow())
    }

    @Test fun unrelatedDismissalBeforeRecoveryCannotSilenceMatchingPlayback() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        val restarted = process()
        restarted.markDelivered("stale")
        assertEquals(id, restarted.beginSnapshotLow())
    }

    @Test fun matchingDismissalAfterClaimInvalidatesBufferedStartAndNoOtherEpisode() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow())
        first.markStarted(id)
        val restarted = process()
        assertEquals(id, restarted.beginSnapshotLow())
        assertTrue(!restarted.markDelivered("stale"))
        assertTrue(!restarted.wasDismissed(id))
        assertTrue(restarted.markDelivered(id))
        assertTrue(restarted.wasDismissed(id))
        restarted.onBatteryOkay()
        assertTrue(!restarted.wasDismissed(requireNotNull(restarted.beginLiveLow())))
    }

    @Test fun oldHealthyStickyDoesNotMaskFreshLowButDoesNotAuthorizeRecovery() {
        val first = process()
        val id = requireNotNull(first.beginLiveLow(allowRecovery = false))
        first.markStarted(id)
        val restarted = process()
        assertNull(restarted.beginLiveLow(allowRecovery = false))
        assertEquals(id, restarted.beginSnapshotLow())
    }

    @Test fun legacyDeliveredMarkerIsStillTerminal() {
        folder.root.resolve("checkpoint").writeText("17:delivered")
        assertNull(process().beginSnapshotLow())
        assertNull(process().beginLiveLow())
    }

    @Test fun deliveredEpisodeIsNotReplayedInAnotherProcess() {
        val first = process()
        first.onBatteryOkay()
        val second = process()
        val episode = requireNotNull(second.beginSnapshotLow())
        second.markStarted(episode)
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
