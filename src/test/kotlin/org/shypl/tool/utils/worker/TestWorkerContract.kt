package org.shypl.tool.utils.worker

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.assistant.AssistantTask
import org.shypl.tool.utils.assistant.ExecutorAssistant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestWorkerContract {

	private class MockAssistant : Assistant {
		override var stopped = false
		val tasks = mutableListOf<() -> Unit>()

		override fun execute(code: () -> Unit): Boolean {
			return !stopped && tasks.add(code)
		}

		override fun charge(code: () -> Unit): AssistantTask {
			execute(code)
			return AssistantTask.DUMMY
		}

		fun runAll() {
			while (tasks.isNotEmpty()) {
				tasks.removeAt(0).invoke()
			}
		}
	}

	private class MockErrorHandler : ErrorHandler {
		val errors = mutableListOf<Pair<String, Throwable?>>()
		val messages get() = errors.map { it.first }

		override fun handleError(message: String, error: Throwable?) {
			errors.add(message to error)
		}
	}

	@Test
	fun excessReleaseInsideTaskIsReported() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		worker.execute { worker.release() }

		assertEquals(listOf("Worker excess release"), errorHandler.messages)
	}

	@Test
	fun captureBalanceInsideTask() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		worker.execute {
			assertTrue(worker.capture())
			worker.release()
			assertTrue(worker.accessible, "Task still owns the worker")
		}

		assertEquals(emptyList(), errorHandler.messages)
	}

	@Test
	fun releaseOnIdleWorkerIsReported() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		worker.release()

		assertEquals(listOf("Worker is not working"), errorHandler.messages)
	}

	@Test
	fun releaseOnNotOwningThreadIsReported() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)

		assertTrue(worker.capture())
		Thread { worker.release() }.apply { start() }.join()

		assertEquals(listOf("Worker release on not owning thread"), errorHandler.messages)
		assertTrue(worker.accessible, "Capture is kept")

		worker.release()
		assistant.runAll()
		assertFalse(worker.working)
		assertEquals(1, errorHandler.errors.size)
	}

	@Test
	fun releaseErrorIsReportedOutsideLock() {
		lateinit var worker: Worker
		val other = AtomicInteger()
		worker = Worker(MockAssistant()) { _, _ ->
			// A thread that needs the worker lock must not be blocked by the report
			val thread = Thread { worker.defer {}; other.incrementAndGet() }
			thread.start()
			thread.join(1000)
		}

		worker.release()

		assertEquals(1, other.get())
	}

	@Test
	fun fatalErrorOfAccessInsideTaskIsReportedOnce() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		assertFailsWith<OutOfMemoryError> {
			worker.execute {
				worker.access { throw OutOfMemoryError() }
			}
		}

		assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)
	}

	@Test
	fun fatalErrorOfQueuedTaskIsReportedOnceWithExecutorAssistant() {
		val executor = Executors.newSingleThreadExecutor { r ->
			Thread(r).apply { uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, _ -> } }
		}
		val errorHandler = MockErrorHandler()
		val worker = Worker(ExecutorAssistant(executor, errorHandler), errorHandler)

		try {
			assertTrue(worker.capture())
			worker.execute { throw OutOfMemoryError() }
			worker.release()

			val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
			while (worker.working && System.nanoTime() < deadline) Thread.yield()

			assertFalse(worker.working)
			assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)
		}
		finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun accessErrorIsReported() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)
		val error = RuntimeException()

		worker.withCapture {
			worker.access { throw error }
		}

		assertEquals(1, errorHandler.errors.size)
		assertSame(error, errorHandler.errors[0].second)
	}

	@Test
	fun interruptedExceptionRestoresInterruptStatus() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		worker.execute { throw InterruptedException() }

		assertTrue(Thread.interrupted())
		assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)
	}

	@Test
	fun virtualMachineErrorIsReportedAndRethrown() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)
		val counter = AtomicInteger()

		assertFailsWith<OutOfMemoryError> {
			worker.execute { throw OutOfMemoryError() }
		}
		assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)

		worker.execute { counter.incrementAndGet() }
		assistant.runAll()
		assertEquals(1, counter.get(), "Worker keeps working after the error")
		assertFalse(worker.working)
	}

	@Test
	fun stackOverflowErrorIsNotRethrown() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		worker.execute { throw StackOverflowError() }

		assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)
	}

	@Test
	fun nestedErrorDoesNotEscape() {
		val assistant = MockAssistant()
		val calls = AtomicInteger()
		lateinit var worker: Worker
		worker = Worker(assistant) { _, _ ->
			calls.incrementAndGet()
			worker.access { throw RuntimeException("nested") }
		}

		worker.execute { throw RuntimeException("outer") }
		assertEquals(1, calls.get())

		worker.execute { throw RuntimeException("next") }
		assistant.runAll()
		assertEquals(2, calls.get(), "Error handling state is reset")
	}

	@Test
	fun stoppedAssistantDiscardsQueue() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)
		val counter = AtomicInteger()

		assertTrue(worker.capture())
		worker.execute { counter.incrementAndGet() }
		worker.execute { counter.incrementAndGet() }
		assistant.stopped = true
		worker.release()

		assertEquals(0, counter.get())
		assertEquals(listOf("Worker next step refused by assistant, it is stopped, 2 queued tasks discarded"), errorHandler.messages)
		assertFalse(worker.working)
		assertTrue(worker.relaxed)
	}

	@Test
	fun stoppedAssistantHasNoSpecialWorkerState() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)
		val counter = AtomicInteger()

		assistant.stopped = true

		// Not working: the task runs inside the call, the queue is empty, so the assistant is not involved
		worker.execute { counter.incrementAndGet() }
		assertEquals(1, counter.get())
		assertFalse(worker.working)

		// Queued: discarded with a report
		worker.defer { counter.incrementAndGet() }
		assertEquals(1, counter.get())
		assertFalse(worker.working)

		assertTrue(worker.withCapture { counter.incrementAndGet() })
		assertEquals(2, counter.get())
		assertFalse(worker.working)

		// Queued while captured: discarded with a report on release
		assertTrue(worker.withCapture { worker.execute { counter.incrementAndGet() } })
		assertEquals(2, counter.get())
		assertFalse(worker.working)

		assertEquals(
			listOf(
				"Worker next step refused by assistant, it is stopped, 1 queued tasks discarded",
				"Worker next step refused by assistant, it is stopped, 1 queued tasks discarded",
			),
			errorHandler.messages
		)
	}

	@Test
	fun stoppedAssistantFailsQueuedSuspendExecute() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)

		runBlocking(Dispatchers.Unconfined) {
			assertTrue(worker.capture())
			val queued = async(SupervisorJob(), CoroutineStart.UNDISPATCHED) { worker.suspendExecute { 1 } }
			assistant.stopped = true
			worker.release()

			assertEquals("Worker task discarded: next step refused by assistant, it is stopped", assertFailsWith<IllegalStateException> { queued.await() }.message)

			// Not working: runs inside the call
			assertEquals(1, worker.suspendExecute { 1 })
		}
		assertEquals(1, errorHandler.errors.size)
	}

	@Test
	fun stoppedAssistantDoesNotKillLivingWorker() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = LivingWorker(assistant, errorHandler)

		assertTrue(worker.capture())
		worker.execute { }
		assistant.stopped = true
		worker.release()

		assertTrue(worker.alive)
		assertEquals(listOf("Worker next step refused by assistant, it is stopped, 1 queued tasks discarded"), errorHandler.messages)

		worker.die()
		assertFalse(worker.alive)
	}

	@Test
	fun suspendExecuteCancellationSkipsTask() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())
		val counter = AtomicInteger()

		runBlocking {
			assertTrue(worker.capture())
			val job = launch(Dispatchers.Unconfined) { worker.suspendExecute { counter.incrementAndGet() } }
			job.cancel()
			job.join()
			worker.release()
			assistant.runAll()
		}

		assertEquals(0, counter.get())
		assertFalse(worker.working)
	}

	@Test
	fun suspendExecuteOnLiveCancellationSkipsTask() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant, MockErrorHandler())
		val counter = AtomicInteger()

		runBlocking {
			assertTrue(worker.capture())
			val job = launch(Dispatchers.Unconfined) { worker.suspendExecuteOnLive { counter.incrementAndGet() } }
			job.cancel()
			job.join()
			worker.release()
			assistant.runAll()
		}

		assertEquals(0, counter.get())
	}

	@Test
	fun suspendExecuteRunsInlineOnFreeWorker() {
		val assistant = MockAssistant()
		val worker = Worker(assistant, MockErrorHandler())

		runBlocking {
			val result = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { worker.suspendExecute { 42 } }
			assertTrue(result.isCompleted)
			assertEquals(42, result.await())
		}
	}

	@Test
	fun suspendExecuteVirtualMachineErrorIsReportedAndRethrown() {
		val assistant = MockAssistant()
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)

		runBlocking(Dispatchers.Unconfined) {
			assertTrue(worker.capture())
			val queued = async(SupervisorJob(), CoroutineStart.UNDISPATCHED) { worker.suspendExecute { throw OutOfMemoryError("task") } }
			worker.release()

			assertFailsWith<OutOfMemoryError> { assistant.runAll() }
			assertEquals("task", assertFailsWith<OutOfMemoryError> { queued.await() }.message)
		}
		assertEquals(listOf("Worker run task uncaught error"), errorHandler.messages)

		assistant.runAll()
		assertFalse(worker.working)
	}

	@Test
	fun refusingAssistantDiscardsQueue() {
		val assistant = object : Assistant {
			override val stopped = false
			override fun execute(code: () -> Unit) = false
			override fun charge(code: () -> Unit) = AssistantTask.DUMMY
		}
		val errorHandler = MockErrorHandler()
		val worker = Worker(assistant, errorHandler)

		runBlocking(Dispatchers.Unconfined) {
			assertTrue(worker.capture())
			val queued = async(SupervisorJob(), CoroutineStart.UNDISPATCHED) { worker.suspendExecute { 1 } }
			worker.release()

			assertEquals("Worker task discarded: next step refused by assistant", assertFailsWith<IllegalStateException> { queued.await() }.message)
		}
		assertEquals(listOf("Worker next step refused by assistant, 1 queued tasks discarded"), errorHandler.messages)
		assertFalse(worker.working)
	}

	@Test
	fun suspendExecuteErrorGoesToCoroutine() {
		val errorHandler = MockErrorHandler()
		val worker = Worker(MockAssistant(), errorHandler)

		runBlocking {
			// The coroutines debug mode may recover the stack trace by copying the exception, so compare by message
			assertEquals("task", assertFailsWith<RuntimeException> { worker.suspendExecute { throw RuntimeException("task") } }.message)
		}
		assertEquals(emptyList(), errorHandler.messages)
	}
}
