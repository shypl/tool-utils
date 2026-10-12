package org.shypl.tool.utils.assistant

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds

class TestExecutorTemporalAssistant {
	@Test
	fun testScheduleRuns() {
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		val latch = CountDownLatch(1)
		
		try {
			assertTrue(assistant.schedule(1.milliseconds) { latch.countDown() }.scheduled)
			assertTrue(latch.await(1, TimeUnit.SECONDS))
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testScheduleRejectsNegativeDelay() {
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		try {
			assertFailsWith<IllegalArgumentException> {
				assistant.schedule(-(1.milliseconds)) {}
			}
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testWhenShutdown() {
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		assertFalse(assistant.stopped)
		executor.shutdownNow()
		assertTrue(assistant.stopped)
		
		assertSame(AssistantTask.DUMMY, assistant.schedule(0.milliseconds) {})
		assertSame(AssistantTask.DUMMY, assistant.repeat(1.milliseconds) {})
	}
	
	@Test
	fun testRepeatRejectsZeroDelay() {
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		try {
			assertFailsWith<IllegalArgumentException> {
				assistant.repeat(0.milliseconds) {}
			}
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testRepeatRunsWithPositiveDelay() {
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		val latch = CountDownLatch(3)
		
		try {
			val cancelable = assistant.repeat(10.milliseconds) {
				latch.countDown()
			}
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			cancelable.cancel()
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testExecutorPolicyIsKept() {
		val executor = ScheduledThreadPoolExecutor(1)
		ExecutorTemporalAssistant(executor) { _, _ -> }
		
		try {
			assertFalse(executor.removeOnCancelPolicy)
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testCanceledTaskIsRemovedFromQueue() {
		val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		try {
			assistant.schedule(1.hours) {}.cancel()
			assistant.repeat(1.hours) {}.cancel()
			
			assertTrue(executor.queue.isEmpty())
		}
		finally {
			executor.shutdownNow()
		}
	}
}