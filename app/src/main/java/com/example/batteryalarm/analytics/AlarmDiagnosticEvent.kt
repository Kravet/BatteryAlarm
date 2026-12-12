package com.example.batteryalarm.analytics

internal data class AlarmDiagnosticEvent(
    val name: String,
    val parameters: Map<String, Any>,
)

/** Small, deterministic event builders for the alarm/monitoring telemetry contract. */
internal object AlarmDiagnosticEventBuilder {
    fun outputResult(source: String, output: String, status: String, alarmId: String? = null) = AlarmDiagnosticEvent(
        name = "alarm_output_result",
        parameters = buildMap {
            put("source", source)
            put("output", output)
            put("status", status)
            alarmId?.let { put("alarm_id", it) }
        },
    )

    fun monitoringLaunch(
        trigger: String, outcome: String, reason: String?, appVisibility: String, monitoringId: String? = null,
    ) = AlarmDiagnosticEvent(
        name = "monitoring_launch",
        parameters = buildMap {
            put("trigger", trigger)
            put("outcome", outcome)
            put("app_visibility", appVisibility)
            reason?.let { put("reason", it) }
            monitoringId?.let { put("monitoring_id", it) }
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
