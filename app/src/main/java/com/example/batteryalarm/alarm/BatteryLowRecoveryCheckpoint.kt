package com.example.batteryalarm.alarm

import android.content.Context
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException

/** A one-shot proof: monitoring saw Android's non-low state in this boot and enabled session.
 * The file is not backed up. A process kill preserves it; reboot, disable, and real low do not.
 * Reads/writes run on the receiver thread or the settings collector, never per battery percentage.
 */
internal class BatteryLowRecoveryCheckpoint(
    private val marker: () -> File,
    private val boot: () -> Int,
    private val storageFailure: (Exception) -> Unit = {},
) {
    private var requested = false
    private var armedInProcess = false
    private var suppressLateLiveLow = false
    private var invalidationFailed = false

    @Synchronized
    fun beginRegistration() {
        // Only a continuously observed receiver can identify a delayed broadcast as an echo.
        suppressLateLiveLow = false
    }

    @Synchronized
    fun setMonitoringRequested(enabled: Boolean) {
        requested = enabled
        if (!enabled) disarm()
    }

    @Synchronized
    fun onBatteryOkay() {
        suppressLateLiveLow = false
        if (!requested) return
        invalidationFailed = false
        armedInProcess = true
        val current = boot()
        if (current >= 0) disk(false) {
            val file = marker()
            if (!file.isFile || file.readText() != current.toString()) file.writeText(current.toString())
            true
        }
    }

    @Synchronized
    fun disarm() {
        armedInProcess = false
        suppressLateLiveLow = false
        invalidationFailed = !disk(false) { eraseProof(marker()); true }
    }

    @Synchronized
    fun onSystemBatteryLow(): Boolean {
        if (suppressLateLiveLow) return false
        disarm()
        return true
    }

    @Synchronized
    fun claimMissedLow(): Boolean {
        if (!requested || invalidationFailed) return false
        val memory = armedInProcess
        armedInProcess = false
        return disk(false) {
            val file = marker()
            if (!file.exists()) return@disk memory
            val current = boot()
            val valid = current >= 0 && file.readText() == current.toString()
            // Remove evidence before notifying: another process cannot claim the same episode.
            eraseProof(file)
            memory || valid
        }.also { claimed -> if (claimed) suppressLateLiveLow = true }
    }

    private fun eraseProof(file: File) {
        if (file.exists() && !file.delete()) {
            // If unlink is denied but the file is writable, invalidate its contents instead.
            file.writeText("")
        }
    }

    private inline fun <T> disk(fallback: T, operation: () -> T): T = try {
        operation()
    } catch (e: IOException) {
        storageFailure(e)
        fallback
    }

    companion object {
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
