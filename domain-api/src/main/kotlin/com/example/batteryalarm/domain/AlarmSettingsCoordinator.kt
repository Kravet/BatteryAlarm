package com.example.batteryalarm.domain

interface AlarmSettingsCoordinator {
    fun start()
    fun onMonitoringPromotionResult(promoted: Boolean)
    fun retryDeferredStart()
}
