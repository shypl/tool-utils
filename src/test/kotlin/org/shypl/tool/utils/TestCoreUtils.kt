package org.shypl.tool.utils

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TestCoreUtils {
	@Test
	fun testCancelableAndCloseable() {
		var firstCanceled = 0
		var secondCanceled = 0
		
		val first = Cancelable { ++firstCanceled }
		val second = Cancelable { ++secondCanceled }
		val composite = Cancelable.composite(first, second)
		
		composite.cancel()
		composite.cancel()
		
		assertEquals(1, firstCanceled)
		assertEquals(1, secondCanceled)
		
		val mediator = MediatorCancelable()
		mediator.assign(first)
		mediator.cancel()
		mediator.cancel()
		
		assertEquals(2, firstCanceled)
		
		mediator.assign(second)
		mediator.release()
		mediator.cancel()
		
		assertEquals(1, secondCanceled)
		
		val closeable = first.asCloseable()
		closeable.close()
		assertEquals(3, firstCanceled)
		
		Cancelable.DUMMY.cancel()
	}
	
	@Test
	fun testErrorHandlerProtectAndFullSafety() {
		var handledMessage: String? = null
		var handledError: Throwable? = null
		
		val handler = ErrorHandler { message, error ->
			handledMessage = message
			handledError = error
		}
		
		handler.protect("boom") {
			error("test")
		}
		
		assertEquals("boom", handledMessage)
		assertNotNull(handledError)
		
		val originalErr = System.err
		val errBuffer = ByteArrayOutputStream()
		try {
			System.setErr(PrintStream(errBuffer))
			
			val explodingHandler = ErrorHandler { _, _ ->
				error("handle failed")
			}
			
			explodingHandler.handleErrorFullSafety("message", IllegalStateException("source"))
		}
		finally {
			System.setErr(originalErr)
		}
		
		val errText = errBuffer.toString()
		assertTrue(errText.contains("Error on handle error after 'message'"))
		assertTrue(errText.contains("Source cause"))
		assertTrue(errText.contains("Handle cause"))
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
	fun testFutureAsCancelable() {
		val future = java.util.concurrent.CompletableFuture<String>()
		val cancelable = future.asCancelable()
		cancelable.cancel()
		assertTrue(future.isCancelled)
	}

	@Test
	fun testCancelableMediatorAssignAndRelease() {
		var canceled = 0
		val c1 = Cancelable { canceled += 1 }
		val c2 = Cancelable { canceled += 2 }

		val mediator = MediatorCancelable()
		mediator.assign(c1)
		mediator.assign(c2)

		mediator.cancel()
		assertEquals(2, canceled)

		mediator.release()
		mediator.cancel()
		assertEquals(2, canceled)
	}

	@Test
	fun testCompositeCancelableEmpty() {
		val composite = Cancelable.composite()
		composite.cancel()
	}

	@Test
	fun testErrorHandlerProtect() {
		var handled = false
		val handler = ErrorHandler { _, _ -> handled = true }
		handler.protect("no logic") {
			// fine
		}
		assertFalse(handled)
		handler.protect("error") {
			error("fail")
		}
		assertTrue(handled)
	}
	
	@Test
	fun testErrorHandlerProtectRestoresInterrupt() {
		var handled: Throwable? = null
		val handler = ErrorHandler { _, e -> handled = e }
		
		handler.protect("interrupted") {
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
		assertEquals(listOf("Executor shutdown dropped 1 accepted tasks"), messages)
	}
	
	@Test
	fun testShutdownGracefullyWithoutDroppedTasks() {
		val executor = ScheduledThreadPoolExecutor(1)
		val messages = mutableListOf<String>()
		
		executor.execute {}
		
		assertTrue(executor.shutdownGracefully(1.seconds) { m, _ -> messages.add(m) })
		assertTrue(messages.isEmpty())
	}
}