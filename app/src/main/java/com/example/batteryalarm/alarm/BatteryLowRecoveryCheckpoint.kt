package com.example.batteryalarm.alarm

import android.content.Context
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.UUID

/** Tracks one low episode across process recreation, scoped to the current boot. */
internal class BatteryLowRecoveryCheckpoint(
    private val marker: () -> File,
    private val boot: () -> Int,
    private val storageFailure: (Exception) -> Unit = {},
) {
    private var requested = false
    private var inFlight: String? = null
    private var dismissedEpisode: String? = null
    private var invalidationFailed = false

    @Synchronized
    fun setMonitoringRequested(enabled: Boolean) {
        requested = enabled
        if (!enabled) disarm()
    }

    @Synchronized
    fun onBatteryOkay() {
        if (requested) prepareEnable()
    }

    @Synchronized
    fun onPowerConnected() {
        inFlight = null
        disk(Unit) {
            val state = readState()
            when {
                state.isActive() -> writeState(DELIVERED)
                state.isPending() -> writeState(ELIGIBLE)
                else -> Unit
            }
        }
    }

    @Synchronized
    fun prepareEnable() {
        inFlight = null
        invalidationFailed = !disk(false) { writeState(ELIGIBLE); true }
    }

    @Synchronized
    fun disarm() {
        inFlight = null
        invalidationFailed = !disk(false) { writeState(SUPPRESSED); true }
    }

    @Synchronized
    fun beginLiveLow(allowRecovery: Boolean = true): String? =
        beginLow(live = true, allowRecovery = allowRecovery)

    @Synchronized
    fun beginSnapshotLow(): String? = beginLow(live = false)

    @Synchronized
    fun markStarted(episode: String) {
        if (inFlight != episode) return
        disk(Unit) {
            // Do not reopen an episode dismissed during start, or a consumed recovery.
            if (readState() == episode) writeState(if (boot() < 0) DELIVERED else ACTIVE + episode)
        }
    }

    @Synchronized
    fun markDelivered(episode: String): Boolean {
        // A notification can outlive the app. Before this process claims recovery,
        // accept only the exact persisted ID; a stale action cannot stop a newer LOW.
        if (inFlight != episode) {
            if (inFlight != null || !disk(false) { readState() == ACTIVE + episode }) return false
            inFlight = episode
        }
        dismissedEpisode = episode
        disk(Unit) { writeState(DELIVERED) }
        return true
    }

    @Synchronized
    fun wasDismissed(episode: String): Boolean = dismissedEpisode == episode

    @Synchronized
    fun releaseUndelivered(episode: String) {
        if (inFlight == episode) inFlight = null
    }

    private fun beginLow(live: Boolean, allowRecovery: Boolean = true): String? {
        if (inFlight != null || (!live && (!requested || invalidationFailed || boot() < 0))) return null
        val newEpisode = UUID.randomUUID().toString()
        val episode = disk(if (live) newEpisode else null) {
            val state = readState()
            when {
                state == DELIVERED || (state == SUPPRESSED && !live) -> null
                state.isActive() && !allowRecovery -> null
                state.isActive() -> disk<String?>(null) {
                    // Only a new process can reach this: a live claim stays inFlight even
                    // if the service registers again. Consume BEFORE attempting recovery
                    // so repeated process deaths cannot create an alarm restart loop.
                    writeState(DELIVERED)
                    state.removePrefix(ACTIVE)
                }
                state.isPending() -> state
                else -> newEpisode.also { writeState(it) }
            }
        }
        inFlight = episode
        return episode
    }

    private fun readState(): String {
        val file = marker()
        if (!file.exists()) return ELIGIBLE
        val record = file.readText()
        // Upgrade from the previous numeric healthy-battery marker.
        return if (record.substringBefore(':') == boot().toString()) {
            record.substringAfter(':', ELIGIBLE)
        } else {
            ELIGIBLE
        }
    }

    private fun writeState(state: String) {
        val target = marker()
        val temporary = File(target.parentFile, "${target.name}.pending")
        try {
            temporary.outputStream().use {
                it.write("${boot()}:$state".toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("Cannot replace battery episode")
        } finally {
            temporary.delete()
        }
    }

    private fun String.isPending(): Boolean = length == UUID_LENGTH

    private fun String.isActive(): Boolean = startsWith(ACTIVE) && removePrefix(ACTIVE).isPending()

    private inline fun <T> disk(fallback: T, operation: () -> T): T = try {
        operation()
    } catch (e: IOException) {
        storageFailure(e)
        fallback
    }

    companion object {
        private const val ELIGIBLE = "eligible"
        private const val SUPPRESSED = "suppressed"
        private const val DELIVERED = "delivered"
        private const val ACTIVE = "active:"
        private const val UUID_LENGTH = 36

        private var instance: BatteryLowRecoveryCheckpoint? = null

        @Synchronized
        fun get(context: Context): BatteryLowRecoveryCheckpoint = instance ?: run {
            val app = context.applicationContext
            val bootCount by lazy { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            BatteryLowRecoveryCheckpoint(
                marker = { File(app.noBackupFilesDir, "healthy-battery-boot") },
                boot = { bootCount },
                storageFailure = { Log.w("BatteryLowCheckpoint", "Cannot update battery checkpoint", it) },
            ).also { instance = it }
        }
    }
}
