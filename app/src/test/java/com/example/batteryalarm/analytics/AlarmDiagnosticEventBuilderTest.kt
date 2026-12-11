package com.example.batteryalarm.analytics

import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmDiagnosticEventBuilderTest {
    @Test
    fun `alarm output event keeps source output and result separate`() {
        val event = AlarmDiagnosticEventBuilder.outputResult(
            source = "test",
            output = "sound",
            status = "playback_requested",
        )

        assertEquals("alarm_output_result", event.name)
        assertEquals(
            mapOf("source" to "test", "output" to "sound", "status" to "playback_requested"),
            event.parameters,
        )
    }

    @Test
    fun `monitoring launch carries bounded outcome and optional reason`() {
        val blocked = AlarmDiagnosticEventBuilder.monitoringLaunch(
            trigger = "service_promotion",
            outcome = "blocked",
            reason = "foreground_promotion_denied",
        )
        val ready = AlarmDiagnosticEventBuilder.monitoringLaunch(
            trigger = "service_promotion",
            outcome = "ready",
            reason = null,
        )

        assertEquals(
            mapOf(
                "trigger" to "service_promotion",
                "outcome" to "blocked",
                "reason" to "foreground_promotion_denied",
            ),
            blocked.parameters,
        )
        assertEquals(mapOf("trigger" to "service_promotion", "outcome" to "ready"), ready.parameters)
    }

    @Test
    fun `monitoring lifecycle explicitly carries unknown process state`() {
        val event = AlarmDiagnosticEventBuilder.monitoringLifecycle("null_intent_start", "unknown")

        assertEquals("monitoring_service_lifecycle", event.name)
        assertEquals(
            mapOf("event" to "null_intent_start", "process_lifecycle" to "unknown"),
            event.parameters,
        )
    }
}
