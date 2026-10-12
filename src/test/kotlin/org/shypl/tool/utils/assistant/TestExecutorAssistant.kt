package org.shypl.tool.utils.assistant

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestExecutorAssistant {
	@Test
	fun testExecuteAndCharge() {
		val executor = Executors.newSingleThreadExecutor()
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		val executeLatch = CountDownLatch(1)
		val chargeLatch = CountDownLatch(1)
		
		try {
			assertTrue(assistant.execute { executeLatch.countDown() })
			val cancelable = assistant.charge { chargeLatch.countDown() }
			assertTrue(cancelable.scheduled)
			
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
		val executed = AtomicBoolean()
		
		assertFalse(assistant.stopped)
		executor.shutdown()
		assertTrue(assistant.stopped)
		
		assertFalse(assistant.execute { executed.set(true) })
		assertSame(AssistantTask.DUMMY, assistant.charge { executed.set(true) })
		
		assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS))
		assertFalse(executed.get())
	}
}
