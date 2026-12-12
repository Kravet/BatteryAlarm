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
    private var invalidationFailed = false

    @Synchronized
    fun beginRegistration() {
        inFlight = null
    }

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
            if (readState().isPending()) writeState(ELIGIBLE)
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
    fun beginLiveLow(): String? = beginLow(live = true)

    @Synchronized
    fun beginSnapshotLow(): String? = beginLow(live = false)

    @Synchronized
    fun markDelivered(episode: String) {
        if (inFlight != episode) return
        disk(false) { writeState(DELIVERED); true }
        // Keep suppressing delayed broadcasts for this episode in the running process.
    }

    @Synchronized
    fun releaseUndelivered(episode: String) {
        if (inFlight == episode) inFlight = null
    }

    private fun beginLow(live: Boolean): String? {
        if (inFlight != null || (!live && (!requested || invalidationFailed || boot() < 0))) return null
        val newEpisode = UUID.randomUUID().toString()
        val episode = disk(if (live) newEpisode else null) {
            val state = readState()
            when {
                state == DELIVERED || (state == SUPPRESSED && !live) -> null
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
