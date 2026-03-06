package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.Cancelable
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TestExecutorAssistant {
	@Test
	fun testExecuteAndCharge() {
		val executor = Executors.newSingleThreadExecutor()
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		val executeLatch = CountDownLatch(1)
		val chargeLatch = CountDownLatch(1)
		
		try {
			assistant.execute { executeLatch.countDown() }
			val cancelable = assistant.charge { chargeLatch.countDown() }
			
			assertTrue(executeLatch.await(1, TimeUnit.SECONDS))
			assertTrue(chargeLatch.await(1, TimeUnit.SECONDS))
			
			cancelable.cancel()
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testExecuteAndChargeWhenShutdown() {
		val executor = Executors.newSingleThreadExecutor()
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		var executed = false
		
		executor.shutdownNow()
		
		assistant.execute { executed = true }
		val cancelable = assistant.charge { executed = true }
		
		assertSame(Cancelable.DUMMY, cancelable)
		Thread.sleep(50)
		assertFalse(executed)
	}
	
	@Test
	fun testTemporalSchedulingBranches() {
		val executor = Executors.newSingleThreadScheduledExecutor()
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		val scheduleLatch = CountDownLatch(1)
		val repeatLatch = CountDownLatch(2)
		
		try {
			assistant.schedule(1.milliseconds) { scheduleLatch.countDown() }
			val repeat = assistant.repeat(1.milliseconds) { repeatLatch.countDown() }
			
			assertTrue(scheduleLatch.await(1, TimeUnit.SECONDS))
			assertTrue(repeatLatch.await(1, TimeUnit.SECONDS))
			
			repeat.cancel()
			
			assertFailsWith<IllegalArgumentException> {
				assistant.schedule(-(1.milliseconds)) {}
			}
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testTemporalWhenShutdown() {
		val executor = Executors.newSingleThreadScheduledExecutor()
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		executor.shutdownNow()
		
		assertSame(Cancelable.DUMMY, assistant.schedule(0.milliseconds) {})
		assertSame(Cancelable.DUMMY, assistant.repeat(1.milliseconds) {})
	}
	
	@Test
	fun testClockAssistantSchedule() {
		val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
		val executor = Executors.newSingleThreadScheduledExecutor()
		val assistant = ExecutorClockAssistant(clock, executor) { _, _ -> }
		val latch = CountDownLatch(2)
		
		try {
			assistant.schedule(LocalDateTime.now(clock).minusDays(1)) { latch.countDown() }
			assistant.schedule(LocalDateTime.now(clock).plusNanos(1_000_000)) { latch.countDown() }
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			assertSame(clock, assistant.clock)
		}
		finally {
			executor.shutdownNow()
		}
	}
	@Test
	fun testShutdown() {
		val executor = Executors.newSingleThreadExecutor()
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		executor.shutdown()
		
		var executed = false
		assistant.execute { executed = true }
		assertFalse(executed)
		
		val cancelable = assistant.charge { executed = true }
		assertEquals(Cancelable.DUMMY, cancelable)
		assertFalse(executed)
	}
}
