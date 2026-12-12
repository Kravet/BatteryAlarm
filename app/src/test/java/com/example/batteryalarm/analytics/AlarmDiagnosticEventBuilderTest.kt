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
            alarmId = "episode-1",
        )

        assertEquals("alarm_output_result", event.name)
        assertEquals(
            mapOf("source" to "test", "output" to "sound", "status" to "playback_requested", "alarm_id" to "episode-1"),
            event.parameters,
        )
    }

    @Test
    fun `monitoring launch carries bounded outcome and optional reason`() {
        val blocked = AlarmDiagnosticEventBuilder.monitoringLaunch(
            trigger = "service_promotion",
            outcome = "blocked",
            reason = "foreground_promotion_denied",
            appVisibility = "background",
            monitoringId = "request-1",
        )
        val ready = AlarmDiagnosticEventBuilder.monitoringLaunch(
            trigger = "service_promotion",
            outcome = "ready",
            reason = null,
            appVisibility = "visible",
            monitoringId = "request-1",
        )

        assertEquals(
            mapOf(
                "trigger" to "service_promotion",
                "outcome" to "blocked",
                "app_visibility" to "background",
                "reason" to "foreground_promotion_denied",
                "monitoring_id" to "request-1",
            ),
            blocked.parameters,
        )
        assertEquals(
            mapOf(
                "trigger" to "service_promotion", "outcome" to "ready",
                "app_visibility" to "visible", "monitoring_id" to "request-1",
            ),
            ready.parameters,
        )
    }

    @Test
    fun `monitoring lifecycle distinguishes unknown from background visibility`() {
        val unknown = AlarmDiagnosticEventBuilder.monitoringLifecycle("created", "unknown")
        val background = AlarmDiagnosticEventBuilder.monitoringLifecycle("null_intent_start", "background")

        assertEquals("monitoring_service_lifecycle", unknown.name)
        assertEquals(
            mapOf("event" to "created", "app_visibility" to "unknown"),
            unknown.parameters,
        )
        assertEquals(
            mapOf("event" to "null_intent_start", "app_visibility" to "background"),
            background.parameters,
        )
    }
}
