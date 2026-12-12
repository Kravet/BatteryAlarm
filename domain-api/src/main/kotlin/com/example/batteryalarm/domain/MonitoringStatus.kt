package com.example.batteryalarm.domain

/** Runtime state of battery monitoring, separate from the saved user preference. */
enum class MonitoringStatus {
    Checking,
    Disabled,
    Starting,
    Active,
    Deferred,
}
