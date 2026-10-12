package org.shypl.tool.utils.worker

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.assistant.AssistantTask
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestLivingWorkerCoverage {
	
	private class MockAssistant : Assistant {
		override val stopped = false
		val tasks = mutableListOf<() -> Unit>()
		override fun execute(code: () -> Unit): Boolean {
			tasks.add(code)
			return true
		}
		
		override fun charge(code: () -> Unit): AssistantTask {
			tasks.add(code)
			return AssistantTask.DUMMY
		}
		
		fun runAll() {
			var limit = 100
			while (tasks.isNotEmpty() && limit-- > 0) {
				tasks.removeAt(0).invoke()
			}
		}
	}
	
	private class MockErrorHandler : ErrorHandler {
		override fun handleError(message: String, error: Throwable?) {}
	}
	
	@Test
	fun testOnLiveMethods() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant, MockErrorHandler())
		val run = AtomicInteger(0)
		
		// 1. accessOnLive - should not run as not accessible
		assertFalse(worker.accessOnLive { run.incrementAndGet() })
		assertEquals(0, run.get())
		
		// 2. withCaptureOnLive
		worker.withCaptureOnLive {
			// inside capture, accessOnLive should work
			assertTrue(worker.accessOnLive { run.incrementAndGet() })
			assertEquals(1, run.get())
		}
		assertEquals(0, assistant.tasks.size) // the queue is empty: no next step
		assertEquals(1, run.get())
		
		// 3. executeOnLive
		worker.executeOnLive { run.incrementAndGet() }
		// executes immediately if not working
		assertEquals(2, run.get())
		assistant.runAll()
		assertEquals(2, run.get())
		
		// 4. deferOnLive
		worker.deferOnLive { run.incrementAndGet() }
		assertEquals(2, run.get()) // deferred
		assistant.runAll()
		assertEquals(3, run.get())
		
		// 5. captureOnLive
		assertTrue(worker.captureOnLive())
		worker.release()
		assistant.runAll()
		
		// 6. accessOrExecuteOnLive
		worker.accessOrExecuteOnLive { run.incrementAndGet() }
		assertEquals(4, run.get()) // immediate execute lambda
		assistant.runAll()
		
		worker.accessOrExecuteOnLive({ run.incrementAndGet() }, { run.addAndGet(10) })
		assertEquals(14, run.get()) // immediate execute onExecute
		assistant.runAll()
		
		// 7. accessOrDeferOnLive
		worker.accessOrDeferOnLive { run.incrementAndGet() }
		assertEquals(14, run.get())
		assistant.runAll()
		assertEquals(15, run.get())
		
		worker.accessOrDeferOnLive({ run.incrementAndGet() }, { run.addAndGet(10) })
		assertEquals(15, run.get())
		assistant.runAll()
		assertEquals(25, run.get())
		
		// 8. Die
		worker.die()
		assistant.runAll()
		assertFalse(worker.alive)
		
		// After die
		assertFalse(worker.accessOnLive { run.incrementAndGet() })
		worker.executeOnLive { run.incrementAndGet() }
		worker.deferOnLive { run.incrementAndGet() }
		assertFalse(worker.captureOnLive())
		assertFalse(worker.withCaptureOnLive { run.incrementAndGet() })
		worker.accessOrExecuteOnLive { run.incrementAndGet() }
		worker.accessOrExecuteOnLive({ run.incrementAndGet() }, { run.addAndGet(10) })
		worker.accessOrDeferOnLive { run.incrementAndGet() }
		worker.accessOrDeferOnLive({ run.incrementAndGet() }, { run.addAndGet(10) })
		
		assistant.runAll()
		assertEquals(25, run.get(), "No tasks should run after die")
	}
	
	@Test
	fun testSuspendExecuteOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant, MockErrorHandler())
		val result = AtomicInteger(0)
		
		suspend {
			result.set(worker.suspendExecuteOnLive { 42 })
		}.startCoroutine(object : Continuation<Unit> {
			override val context = EmptyCoroutineContext
			override fun resumeWith(result: Result<Unit>) {}
		})
		
		assistant.runAll()
		assertEquals(42, result.get())
	}
}
