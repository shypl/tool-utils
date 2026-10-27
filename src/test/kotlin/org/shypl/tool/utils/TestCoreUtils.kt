package org.shypl.tool.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TestCoreUtils {
	@Test
	fun testCompositeAndLateCancelable() {
		var firstCanceled = 0
		var secondCanceled = 0
		
		val first = Cancelable { ++firstCanceled }
		val second = Cancelable { ++secondCanceled }
		val composite = CompositeCancelable(first, second)
		
		composite.cancel()
		composite.cancel()
		
		assertEquals(1, firstCanceled)
		assertEquals(1, secondCanceled)
		
		val late = LateCancelable()
		late.assign(first)
		late.cancel()
		late.cancel()
		
		assertEquals(2, firstCanceled)
		
		// assign after cancel cancels the new target right away
		late.assign(second)
		assertEquals(2, secondCanceled)
		
		Cancelable.DUMMY.cancel()
	}
	
	@Test
	fun testRethrowAfter() {
		val error = IllegalStateException("primary")
		var finalized = false
		assertSame(error, assertFailsWith<IllegalStateException> { ErrorHandler.rethrowAfter(error) { finalized = true } })
		assertTrue(finalized)
		assertEquals(0, error.suppressed.size)

		assertSame(error, assertFailsWith<IllegalStateException> { ErrorHandler.rethrowAfter(error) { error("finalizer") } })
		assertEquals(listOf("finalizer"), error.suppressed.map { it.message })

		// the same error thrown by the finalizer is not attached to itself
		assertSame(error, assertFailsWith<IllegalStateException> { ErrorHandler.rethrowAfter(error) { throw error } })
		assertEquals(1, error.suppressed.size)
	}

	@Test
	fun testErrorHandlerCatchingAndFullSafety() {
		var handledMessage: String? = null
		var handledError: Throwable? = null
		
		val handler = ErrorHandler { message, error ->
			handledMessage = message
			handledError = error
		}
		
		handler.catching({ "boom" }) {
			error("test")
		}
		
		assertEquals("boom", handledMessage)
		assertNotNull(handledError)
		
		// An error of the handler itself goes to the logger (System.err only if the logger fails too), never to the caller
		val explodingHandler = ErrorHandler { _, _ ->
			error("handle failed")
		}
		explodingHandler.handleErrorFullSafety("message", IllegalStateException("source"))
		
		// A VirtualMachineError too
		ErrorHandler { _, _ -> throw OutOfMemoryError() }.handleErrorFullSafety("message")
	}
	
	@Test
	fun testSluice() {
		val sluice = Sluice(opened = false)
		var passed = 0
		
		assertFalse(sluice.opened)
		assertFalse(sluice.pass { ++passed })
		assertEquals(0, passed)
		
		assertTrue(sluice.open())
		assertFalse(sluice.open())
		
		assertTrue(sluice.pass { ++passed })
		assertEquals(1, passed)
		
		sluice.passage.withLock {
			assertTrue(sluice.opened)
		}
		
		assertTrue(sluice.close())
		assertFalse(sluice.close())
		assertFalse(sluice.pass { ++passed })
		assertEquals(1, passed)
	}
	
	@Test
	fun testStartableStoppableAndCloseableDummy() {
		var started = 0
		var stopped = 0
		
		val startable = Startable {
			++started
			Stoppable { ++stopped }
		}
		
		startable.start()?.stop()
		
		assertEquals(1, started)
		assertEquals(1, stopped)
		
		Startable.DUMMY.start().also { assertNull(it) }
		Stoppable.DUMMY.stop()
		Closeable_DUMMY.close()
	}

	@Test
	fun testLateAssignsOnce() {
		var canceled = 0
		val late = LateCancelable()
		late.assign { canceled += 1 }
		assertFailsWith<IllegalStateException> { late.assign { canceled += 2 } }
		
		late.cancel()
		assertEquals(1, canceled)
		
		val preassigned = LateCancelable { canceled += 4 }
		assertFailsWith<IllegalStateException> { preassigned.assign { canceled += 8 } }
		preassigned.cancel()
		assertEquals(5, canceled)
	}
	
	@Test
	fun testLateFiresOnce() {
		var canceled = 0
		val cancelable = LateCancelable(Cancelable { ++canceled })
		cancelable.cancel()
		cancelable.cancel()
		assertEquals(1, canceled)
		
		var closed = 0
		val closeable = LateCloseable()
		closeable.close()
		closeable.assign { ++closed }
		closeable.close()
		assertEquals(1, closed)
		
		var stopped = 0
		val stoppable = LateStoppable()
		stoppable.assign { stopped += 1 }
		stoppable.stop()
		stoppable.stop()
		stoppable.assign { stopped += 2 }
		assertEquals(3, stopped)
	}
	
	@Test
	fun testCompositeCloseableAndStoppable() {
		var closed = 0
		val closeable = CompositeCloseable(listOf(Closeable { ++closed }, Closeable { ++closed }))
		closeable.close()
		closeable.close()
		assertEquals(2, closed)
		
		var stopped = 0
		val stoppable = CompositeStoppable(Stoppable { ++stopped }, Stoppable { ++stopped })
		stoppable.stop()
		stoppable.stop()
		assertEquals(2, stopped)
	}
	
	@Test
	fun testCompositeCancelableEmpty() {
		val composite = CompositeCancelable()
		composite.cancel()
	}

	@Test
	fun testErrorHandlerCatching() {
		var handled = false
		val handler = ErrorHandler { _, _ -> handled = true }
		handler.catching({ "no logic" }) {
			// fine
		}
		assertFalse(handled)
		handler.catching({ "error" }) {
			error("fail")
		}
		assertTrue(handled)
	}
	
	@Test
	fun testErrorHandlerCatchingRestoresInterrupt() {
		var handled: Throwable? = null
		val handler = ErrorHandler { _, e -> handled = e }
		
		handler.catching({ "interrupted" }) {
			throw InterruptedException()
		}
		
		assertTrue(Thread.interrupted())
		assertTrue(handled is InterruptedException)
	}
	
	@Test
	fun testShutdownGracefullyReportsDroppedTasks() {
		val executor = ScheduledThreadPoolExecutor(1)
		val messages = mutableListOf<String>()
		
		executor.schedule({}, 1, TimeUnit.HOURS)
		
		assertTrue(executor.shutdownGracefully(10.milliseconds) { m, _ -> messages.add(m) })
		assertEquals(listOf("Executor shutdown dropped accepted tasks"), messages)
	}
	
	@Test
	fun testShutdownGracefullyIgnoresCanceledTasks() {
		val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
		val messages = mutableListOf<String>()
		val block = CountDownLatch(1)
		
		// keeps the executor from terminating until shutdownNow interrupts it
		executor.execute {
			try {
				block.await()
			}
			catch (_: InterruptedException) {
			}
		}
		// a canceled task stays in the queue of a ThreadPoolExecutor and is returned by shutdownNow
		executor.submit {}.cancel(false)
		
		assertTrue(executor.shutdownGracefully(10.milliseconds) { m, _ -> messages.add(m) })
		assertTrue(messages.isEmpty())
	}
	
	@Test
	fun testShutdownGracefullyWithoutDroppedTasks() {
		val executor = ScheduledThreadPoolExecutor(1)
		val messages = mutableListOf<String>()
		
		executor.execute {}
		
		assertTrue(executor.shutdownGracefully(1.seconds) { m, _ -> messages.add(m) })
		assertTrue(messages.isEmpty())
	}
	
	@Test
	fun testCompositeFiresAllTargetsOnceDespiteErrors() {
		val fired = mutableListOf<Int>()
		val composite = CompositeCancelable(
			Cancelable { fired.add(1) },
			Cancelable { fired.add(2); error("first") },
			Cancelable { fired.add(3); error("second") },
			Cancelable { fired.add(4) },
		)
		
		val error = assertFailsWith<IllegalStateException> { composite.cancel() }
		assertEquals("first", error.message)
		assertEquals(listOf("second"), error.suppressed.map { it.message })
		assertEquals(listOf(1, 2, 3, 4), fired)
		
		composite.cancel()
		assertEquals(listOf(1, 2, 3, 4), fired)
	}
	
	@Test
	fun testShutdownGracefullyInterrupted() {
		val executor = ScheduledThreadPoolExecutor(1)
		val started = java.util.concurrent.CountDownLatch(1)
		val stop = java.util.concurrent.atomic.AtomicBoolean()
		// ignores interrupts, so the executor can't terminate
		executor.execute {
			started.countDown()
			@Suppress("ControlFlowWithEmptyBody")
			while (!stop.get()) {
			}
		}
		started.await()
		
		Thread.currentThread().interrupt()
		assertFalse(executor.shutdownGracefully(1.seconds))
		assertTrue(Thread.interrupted(), "Interrupt status should be restored")
		
		stop.set(true)
		assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS))
	}
}
