package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TestExecutorClockAssistant {
	@Test
	fun testSchedule() {
		val fixedInstant = Instant.parse("2024-01-01T10:00:00Z")
		val clock = object : Clock {
			override fun now() = fixedInstant
		}
		val executor = Executors.newSingleThreadScheduledExecutor()
		val handler = ErrorHandler { _, _ -> }
		
		val assistant = ExecutorClockAssistant(clock, executor, handler)
		
		var executed = false
		val point = clock.now() + 1.seconds
		
		assistant.schedule(point) {
			executed = true
		}
		
		// Assistant calculates delay based on clock.now() at the time of schedule.
		// If we use fixed clock, it will always be the same.
		// Delay will be 1 second.
		
		// Wait for it
		Thread.sleep(1500)
		assertTrue(executed)
		
		executor.shutdown()
	}
}
