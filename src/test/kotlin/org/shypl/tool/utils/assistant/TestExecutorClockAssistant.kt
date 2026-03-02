package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertTrue

class TestExecutorClockAssistant {
	@Test
	fun testSchedule() {
		val fixedInstant = Instant.parse("2024-01-01T10:00:00Z")
		val clock = Clock.fixed(fixedInstant, ZoneId.of("UTC"))
		val executor = Executors.newSingleThreadScheduledExecutor()
		val handler = ErrorHandler { _, _ -> }
		
		val assistant = ExecutorClockAssistant(clock, executor, handler)
		
		var executed = false
		val point = LocalDateTime.now(clock).plusSeconds(1)
		
		assistant.schedule(point) {
			executed = true
		}
		
		// Assistant calculates delay based on LocalDateTime.now(clock) at the time of schedule.
		// If we use fixed clock, it will always be the same.
		// Delay will be 1 second.
		
		// Wait for it
		Thread.sleep(1500)
		assertTrue(executed)
		
		executor.shutdown()
	}
}
