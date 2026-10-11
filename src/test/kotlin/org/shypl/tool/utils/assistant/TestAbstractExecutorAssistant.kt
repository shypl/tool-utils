package org.shypl.tool.utils.assistant

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.worker.Worker
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TestAbstractExecutorAssistant {
	private class RecordingErrorHandler : ErrorHandler {
		val errors: MutableList<Pair<String, Throwable?>> = Collections.synchronizedList(mutableListOf())
		
		override fun handleError(message: String, error: Throwable?) {
			errors.add(message to error)
		}
	}
	
	@Test
	fun testRejectionIsReported() {
		val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, SynchronousQueue())
		val handler = RecordingErrorHandler()
		val assistant = ExecutorAssistant(executor, handler)
		val block = CountDownLatch(1)
		
		try {
			executor.execute { block.await() }
			
			assertFalse(assistant.execute {})
			val cancelable = assistant.charge {}
			
			assertSame(AssistantTask.DUMMY, cancelable)
			assertFalse(cancelable.scheduled)
			assertEquals(2, handler.errors.size)
			handler.errors.forEach {
				assertEquals("Assistant code rejected", it.first)
				assertIs<RejectedExecutionException>(it.second)
			}
		}
		finally {
			block.countDown()
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testRejectionOnConcurrentShutdownIsSilent() {
		val executor = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, SynchronousQueue()) {
			override fun execute(command: Runnable) {
				shutdown()
				super.execute(command)
			}
		}
		val handler = RecordingErrorHandler()
		val assistant = ExecutorAssistant(executor, handler)
		
		assertFalse(assistant.execute {})
		assertTrue(assistant.stopped)
		
		assertTrue(handler.errors.isEmpty())
	}
	
	@Test
	fun testChargeRejectionOnConcurrentShutdownIsSilent() {
		val executor = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, SynchronousQueue()) {
			override fun execute(command: Runnable) {
				shutdown()
				super.execute(command)
			}
		}
		val handler = RecordingErrorHandler()
		val assistant = ExecutorAssistant(executor, handler)
		
		assertSame(AssistantTask.DUMMY, assistant.charge {})
		assertTrue(handler.errors.isEmpty())
	}
	
	@Test
	fun testScheduleRejectionOnConcurrentShutdownIsSilent() {
		val executor = object : ScheduledThreadPoolExecutor(1) {
			override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
				shutdown()
				return super.schedule(command, delay, unit)
			}
		}
		val handler = RecordingErrorHandler()
		val assistant = ExecutorTemporalAssistant(executor, handler)
		
		assertSame(AssistantTask.DUMMY, assistant.schedule(1.milliseconds) {})
		assertTrue(handler.errors.isEmpty())
	}
	
	@Test
	fun testCodeErrorIsRouted() {
		val executor = Executors.newSingleThreadExecutor()
		val latch = CountDownLatch(2)
		val errors = Collections.synchronizedList(mutableListOf<Throwable?>())
		val assistant = ExecutorAssistant(executor) { _, e ->
			errors.add(e)
			latch.countDown()
		}
		
		try {
			assistant.execute { throw IllegalStateException("execute") }
			assistant.charge { throw IllegalStateException("charge") }
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			assertEquals(listOf("execute", "charge"), errors.map { it?.message })
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	@Test
	fun testRepeatContinuesAfterCodeError() {
		val executor = ScheduledThreadPoolExecutor(1)
		val latch = CountDownLatch(3)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> latch.countDown() }
		
		try {
			val cancelable = assistant.repeat(1.milliseconds) { throw IllegalStateException() }
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			cancelable.cancel()
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	/** Runs every task inside the submitting call, violating the [Assistant] guarantee. */
	private class InlineExecutor : AbstractExecutorService() {
		override fun execute(command: Runnable) = command.run()
		override fun shutdown() {}
		override fun shutdownNow(): List<Runnable> = emptyList()
		override fun isShutdown() = false
		override fun isTerminated() = false
		override fun awaitTermination(timeout: Long, unit: TimeUnit) = false
	}
	
	@Test
	fun testCodeRunInsideSubmittingCallIsDiscarded() {
		val handler = RecordingErrorHandler()
		val assistant = ExecutorAssistant(InlineExecutor(), handler)
		var executed = false
		
		assertFalse(assistant.execute { executed = true })
		val task = assistant.charge { executed = true }
		
		assertSame(AssistantTask.DUMMY, task)
		assertFalse(executed)
		assertEquals(2, handler.errors.size)
		handler.errors.forEach {
			assertEquals("Assistant code discarded: executor ran it inside the submitting call", it.first)
		}
	}
	
	@Test
	fun testWorkerOnInlineExecutorDoesNotHang() {
		val handler = RecordingErrorHandler()
		val worker = Worker(ExecutorAssistant(InlineExecutor(), handler), handler)
		var executed = false
		var queued = false

		worker.execute {
			executed = true
			worker.execute { queued = true }
		}

		assertTrue(executed)
		assertFalse(queued)
		assertFalse(worker.working)
		assertEquals(
			listOf(
				"Assistant code discarded: executor ran it inside the submitting call",
				"Worker next step refused by assistant, 1 queued tasks discarded",
			),
			handler.errors.map { it.first }
		)
	}
	
	@Test
	fun testLosingRejectionPoliciesAreNotAccepted() {
		val policies = listOf(
			ThreadPoolExecutor.DiscardPolicy(),
			ThreadPoolExecutor.DiscardOldestPolicy(),
			ThreadPoolExecutor.CallerRunsPolicy(),
		)
		for (policy in policies) {
			val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, SynchronousQueue(), policy)
			try {
				assertFailsWith<IllegalArgumentException> { ExecutorAssistant(executor) { _, _ -> } }
			}
			finally {
				executor.shutdownNow()
			}
		}
		
		val scheduled = ScheduledThreadPoolExecutor(1, ThreadPoolExecutor.DiscardPolicy())
		try {
			assertFailsWith<IllegalArgumentException> { ExecutorTemporalAssistant(scheduled) { _, _ -> } }
		}
		finally {
			scheduled.shutdownNow()
		}
		
		val abort = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, SynchronousQueue(), ThreadPoolExecutor.AbortPolicy())
		try {
			ExecutorAssistant(abort) { _, _ -> }
		}
		finally {
			abort.shutdownNow()
		}
	}
	
	@Test
	fun testCodeSubmittedFromExecutorThreadRuns() {
		val executor = Executors.newSingleThreadExecutor()
		val handler = RecordingErrorHandler()
		val assistant = ExecutorAssistant(executor, handler)
		val latch = CountDownLatch(1)
		
		try {
			assistant.execute { assistant.execute { latch.countDown() } }
			
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			assertTrue(handler.errors.isEmpty())
		}
		finally {
			executor.shutdownNow()
		}
	}
	
	private class StubAssistant(override val stopped: Boolean) : Assistant {
		override fun execute(code: () -> Unit) = throw UnsupportedOperationException()
		override fun charge(code: () -> Unit) = throw UnsupportedOperationException()
	}
	
	private fun runCode(stopped: Boolean, handler: ErrorHandler, code: () -> Unit) {
		CodeSafetyRunner(code, StubAssistant(stopped), handler).apply { submitted() }.run()
	}
	
	@Test
	fun testInterruptionRestoresFlag() {
		val handler = RecordingErrorHandler()
		
		runCode(false, handler) { throw InterruptedException() }
		
		assertTrue(Thread.interrupted())
		assertIs<InterruptedException>(handler.errors.single().second)
	}
	
	@Test
	fun testInterruptionOnStoppedIsNotReported() {
		val handler = RecordingErrorHandler()
		
		runCode(true, handler) { throw InterruptedException() }
		
		assertTrue(Thread.interrupted())
		assertTrue(handler.errors.isEmpty())
	}
	
	@Test
	fun testVirtualMachineErrorIsRethrown() {
		val handler = RecordingErrorHandler()
		val error = OutOfMemoryError("test")
		
		assertSame(error, assertFailsWith<OutOfMemoryError> { runCode(false, handler) { throw error } })
		assertSame(error, handler.errors.single().second)
	}
	
	@Test
	fun testStackOverflowErrorIsNotRethrown() {
		val handler = RecordingErrorHandler()
		
		runCode(false, handler) { throw StackOverflowError() }
		
		assertIs<StackOverflowError>(handler.errors.single().second)
	}
	
	@Test
	fun testRepeatStopsOnVirtualMachineError() {
		val executor = ScheduledThreadPoolExecutor(1)
		val runs = AtomicInteger()
		val reported = CountDownLatch(1)
		val assistant = ExecutorTemporalAssistant(executor) { _, _ -> reported.countDown() }
		
		try {
			assistant.repeat(1.milliseconds) {
				runs.incrementAndGet()
				throw OutOfMemoryError("test")
			}
			
			assertTrue(reported.await(1, TimeUnit.SECONDS))
			Thread.sleep(50)
			assertEquals(1, runs.get())
		}
		finally {
			executor.shutdownNow()
		}
	}
}