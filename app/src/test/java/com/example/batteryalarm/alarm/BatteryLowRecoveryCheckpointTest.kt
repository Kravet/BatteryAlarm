package com.example.batteryalarm.alarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BatteryLowRecoveryCheckpointTest {
    @get:Rule val folder = TemporaryFolder()

    private fun process(boot: Int = 17) =
        BatteryLowRecoveryCheckpoint({ folder.root.resolve("checkpoint") }, { boot })
            .apply { setMonitoringRequested(true) }

    @Test fun newProcessClaimsProvenCrossingOnce() {
        process().onBatteryOkay()
        assertTrue(process().claimMissedLow())
        assertFalse(process().claimMissedLow())
    }

    @Test fun liveLowDisarmsBeforeAcknowledgementAndDeath() {
        process().apply { onBatteryOkay(); disarm() }
        assertFalse(process().claimMissedLow())
    }

    @Test fun delayedRealBroadcastDoesNotReplayAnAlreadyRecoveredAndDismissedLow() {
        process().onBatteryOkay()
        val recreated = process()
        assertTrue(recreated.claimMissedLow()) // User acknowledges this alarm before live delivery.
        assertFalse(recreated.onSystemBatteryLow())
        recreated.onBatteryOkay()
        assertTrue(recreated.onSystemBatteryLow())
    }

    @Test fun powerOrANewReceiverCanAcceptGenuineLowAfterRecovery() {
        val first = process()
        first.onBatteryOkay()
        assertTrue(first.claimMissedLow())
        first.disarm() // A physical power connection stops the episode.
        assertTrue(first.onSystemBatteryLow()) // Android can notify again on unplug while low.
        first.onBatteryOkay()
        assertTrue(first.claimMissedLow())
        first.beginRegistration()
        assertTrue(first.onSystemBatteryLow())
    }

    @Test fun unchangedDesiredStateCanRearmAfterInterruptedSettingsWrite() {
        val first = process()
        first.onBatteryOkay()
        first.disarm() // Invalidate before changing settings; commit may fail.
        assertFalse(first.claimMissedLow())
        first.onBatteryOkay()
        assertTrue(process().claimMissedLow())
    }

    @Test fun nonRemovableButWritableMarkerIsInvalidatedBeforeLiveAlarm() {
        val path = folder.root.resolve("checkpoint")
        val marker = object : java.io.File(path.path) { override fun delete() = false }
        val state = BatteryLowRecoveryCheckpoint({ marker }, { 17 })
        state.setMonitoringRequested(true)
        state.onBatteryOkay()
        assertTrue(state.onSystemBatteryLow())
        assertFalse(process().claimMissedLow())
    }

    @Test fun storageFailureRefusesSyntheticClaimButDoesNotSuppressRealLow() {
        val path = folder.root.resolve("checkpoint")
        path.mkdir()
        path.resolve("cannot-delete-nonempty-directory").createNewFile()
        val failures = mutableListOf<Exception>()
        val state = BatteryLowRecoveryCheckpoint({ path }, { 17 }, failures::add)
        state.setMonitoringRequested(true)
        state.onBatteryOkay()
        assertFalse(state.claimMissedLow())
        assertTrue(state.onSystemBatteryLow())
        assertTrue(failures.isNotEmpty())
    }

    @Test fun noHistoryOrUnknownBootCannotReplayOnColdStart() {
        assertFalse(process().claimMissedLow())
        process(-1).onBatteryOkay()
        assertFalse(process(-1).claimMissedLow())
    }

    @Test fun proofDoesNotSurviveRebootOrDisableAndReenable() {
        process().onBatteryOkay()
        assertFalse(process(18).claimMissedLow())
        process().apply { onBatteryOkay(); setMonitoringRequested(false); onBatteryOkay() }
        assertFalse(process().claimMissedLow())
    }
}
