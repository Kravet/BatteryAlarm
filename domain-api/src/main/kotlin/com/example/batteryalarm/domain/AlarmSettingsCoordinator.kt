package com.example.batteryalarm.domain

interface AlarmSettingsCoordinator {
    fun start()
    fun retryDeferredStart()
}
