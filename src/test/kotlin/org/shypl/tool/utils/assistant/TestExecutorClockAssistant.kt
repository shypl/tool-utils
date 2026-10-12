package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

class TestExecutorClockAssistant {
	@Test
	fun testSchedule() {
		val fixedInstant = Instant.parse("2024-01-01T10:00:00Z")
		val clock = object : Clock {
			override fun now() = fixedInstant
		}
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorClockAssistant(clock, executor, ErrorHandler { _, _ -> })
		val latch = CountDownLatch(1)
		
		try {
			// The delay is computed by clock.now() at scheduling time, the fixed clock makes it exactly 100 ms
			val start = System.nanoTime()
			assistant.schedule(clock.now() + 100.milliseconds) {
				latch.countDown()
			}
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			assertTrue((System.nanoTime() - start).nanoseconds >= 100.milliseconds)
			assertSame(clock, assistant.clock)
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testSchedulePastPoint() {
		val now = Instant.parse("2024-01-01T10:00:00Z")
		val clock = object : Clock {
			override fun now() = now
		}
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorClockAssistant(clock, executor) { _, _ -> }
		val latch = CountDownLatch(1)
		
		try {
			assistant.schedule(now - 1.days) { latch.countDown() }
			assertTrue(latch.await(1, TimeUnit.SECONDS))
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testScheduleDistantFuturePoint() {
		val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
		val assistant = ExecutorClockAssistant(Clock.System, executor) { _, _ -> }
		
		try {
			val cancelable = assistant.schedule(Instant.DISTANT_FUTURE) {}
			assertEquals(1, executor.queue.size)
			
			cancelable.cancel()
			assertTrue(executor.queue.isEmpty())
		}
		finally {
			executor.shutdownNow()
		}
	}
}