package com.example.batteryalarm.analytics

internal data class AlarmDiagnosticEvent(
    val name: String,
    val parameters: Map<String, Any>,
)

/** Small, deterministic event builders for the alarm/monitoring telemetry contract. */
internal object AlarmDiagnosticEventBuilder {
    fun outputResult(source: String, output: String, status: String) = AlarmDiagnosticEvent(
        name = "alarm_output_result",
        parameters = mapOf("source" to source, "output" to output, "status" to status),
    )

    fun monitoringLaunch(trigger: String, outcome: String, reason: String?, appVisibility: String) = AlarmDiagnosticEvent(
        name = "monitoring_launch",
        parameters = buildMap {
            put("trigger", trigger)
            put("outcome", outcome)
            put("app_visibility", appVisibility)
            reason?.let { put("reason", it) }
        },
    )

    fun monitoringDesiredActual(desired: Boolean, actual: String) = AlarmDiagnosticEvent(
        name = "monitoring_desired_actual",
        parameters = mapOf("desired" to desired, "actual" to actual),
    )

    fun monitoringLifecycle(event: String, appVisibility: String) = AlarmDiagnosticEvent(
        name = "monitoring_service_lifecycle",
        parameters = mapOf("event" to event, "app_visibility" to appVisibility),
    )

    fun monitoringInterruption(reason: String) = AlarmDiagnosticEvent(
        name = "monitoring_interruption",
        parameters = mapOf("reason" to reason),
    )
}
