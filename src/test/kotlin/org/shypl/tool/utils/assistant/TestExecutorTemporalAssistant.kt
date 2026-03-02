package org.shypl.tool.utils.assistant

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TestExecutorTemporalAssistant {
	@Test
	fun testRepeatRejectsZeroDelay() {
		val executor = Executors.newSingleThreadScheduledExecutor()
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		
		try {
			assertFailsWith<IllegalArgumentException> {
				assistant.repeat(0, TimeUnit.MILLISECONDS) {}
			}
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testRepeatRunsWithPositiveDelay() {
		val executor = Executors.newSingleThreadScheduledExecutor()
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> }
		val latch = CountDownLatch(3)
		
		try {
			val cancelable = assistant.repeat(10, TimeUnit.MILLISECONDS) {
				latch.countDown()
			}
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			cancelable.cancel()
		}
		finally {
			executor.shutdownNow()
		}
	}
}
