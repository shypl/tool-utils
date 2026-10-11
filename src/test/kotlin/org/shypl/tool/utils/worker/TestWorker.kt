package org.shypl.tool.utils.worker

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.assistant.AssistantTask
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestWorker {

	private class MockAssistant : Assistant {
		override val stopped = false
		val tasks = Collections.synchronizedList(mutableListOf<() -> Unit>())

		override fun execute(code: () -> Unit): Boolean {
			tasks.add(code)
			return true
		}

		override fun charge(code: () -> Unit): AssistantTask {
			tasks.add(code)
			return AssistantTask.DUMMY
		}

		fun runNext() {
			if (tasks.isNotEmpty()) {
				tasks.removeAt(0).invoke()
			}
		}
	}

	private class MockErrorHandler : ErrorHandler {
		val errors = mutableListOf<Pair<String, Throwable?>>()
		override fun handleError(message: String, error: Throwable?) {
			errors.add(message to error)
		}
	}

	@Test
	fun testSequentialExecution() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())
		val counter = AtomicInteger(0)

		worker.execute { counter.incrementAndGet() }
		worker.execute { counter.incrementAndGet() }

		assertEquals(1, counter.get(), "First task should run immediately")
		assertEquals(1, assistant.tasks.size, "Second task should be scheduled")

		assistant.runNext()
		assertEquals(2, counter.get(), "Second task should run after assistant.runNext()")
		assertEquals(1, assistant.tasks.size, "Should have nextTask scheduled")
		
		// One more for nextTask check
		assistant.runNext() // nextTask finds nothing
		assertEquals(0, assistant.tasks.size)
		assertFalse(worker.working)
	}

	@Test
	fun testCaptureRelease() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())

		assertTrue(worker.capture())
		assertTrue(worker.working)
		assertTrue(worker.accessible)

		val taskRun = AtomicInteger(0)
		worker.execute { taskRun.incrementAndGet() }
		assertEquals(0, taskRun.get(), "Task should be queued while captured")
		assertEquals(0, assistant.tasks.size, "No next task scheduled yet")

		worker.release()
		assertEquals(1, assistant.tasks.size, "Release should schedule next task")
		
		assistant.runNext()
		assertEquals(1, taskRun.get())
	}

	@Test
	fun testNestedCaptureRelease() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())
		val sideTaskRun = AtomicInteger(0)

		// 1. Capture worker
		assertTrue(worker.capture(), "Initial capture")
		
		// 2. Schedule a side task
		worker.execute { sideTaskRun.incrementAndGet() }
		assertEquals(0, sideTaskRun.get())
		assertEquals(0, assistant.tasks.size)

		// 3. Nested capture
		assertTrue(worker.capture(), "Nested capture")
		
		// 4. Nested release
		worker.release() 
		
		// FIXED: Release should NOT schedule next task yet
		assertEquals(0, assistant.tasks.size, "Release should NOT schedule next task while nested")
		
		// 5. Outer release
		worker.release()
		assertEquals(1, assistant.tasks.size, "Outer release should schedule next task")
		
		assistant.runNext()
		assertEquals(1, sideTaskRun.get())
	}
	
	@Test
	fun testConcurrentExecution() {
		// Use a real assistant (simple one)
		val assistant = object : Assistant {
			override val stopped = false
			override fun execute(code: () -> Unit): Boolean {
				Thread { code() }.start()
				return true
			}
			override fun charge(code: () -> Unit): AssistantTask {
				execute(code)
				return AssistantTask.DUMMY
			}
		}
		
		val worker = Worker(assistant, MockErrorHandler())
		val threads = 10
		val tasksPerThread = 100
		val totalTasks = threads * tasksPerThread
		val counter = AtomicInteger(0)
		val latch = CountDownLatch(totalTasks)
		
		repeat(threads) {
			Thread {
				repeat(tasksPerThread) {
					worker.execute {
						counter.incrementAndGet()
						latch.countDown()
					}
				}
			}.start()
		}
		
		assertTrue(latch.await(10, TimeUnit.SECONDS), "Tasks should complete")
		assertEquals(totalTasks, counter.get())
	}

	@Test
	fun testErrorHandling() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)
		
		worker.execute {
			throw RuntimeException("Test error")
		}
		
		assertEquals(1, errorHandler.errors.size)
		assertEquals("Worker run task uncaught error", errorHandler.errors[0].first)
	}

	@Test
	fun testUnreleasedCapture() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)
		
		worker.execute {
			worker.capture() // No release
		}
		
		// Task completion should detect unreleased capture
		assertEquals(1, errorHandler.errors.size)
		assertEquals("Worker unreleased capture on task completion", errorHandler.errors[0].first)
		
		// But worker should still be usable
		assistant.runNext() // nextTask finds nothing
		assertFalse(worker.working)
	}

	@Test
	fun testRelaxed() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())

		assertTrue(worker.relaxed, "Initially relaxed")

		worker.execute {
			assertTrue(worker.relaxed, "Relaxed with one task running (queue empty)")
			worker.execute { }
			assertFalse(worker.relaxed, "Not relaxed when second task is queued")
		}

		assistant.runNext()
		assertTrue(worker.relaxed, "Relaxed when second task starts (queue empty)")

		assistant.runNext() // nextTask finds nothing
		assertTrue(worker.relaxed, "Relaxed when idle")
	}

	@Test
	fun testDeferRelaxed() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())

		worker.defer { }
		assertFalse(worker.relaxed, "Not relaxed after defer")

		assistant.runNext()
		assertTrue(worker.relaxed, "Relaxed when deferred task starts")
	}
}
