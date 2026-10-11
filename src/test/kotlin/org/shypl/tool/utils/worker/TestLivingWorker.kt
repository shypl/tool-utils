package org.shypl.tool.utils.worker

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.assistant.Assistant
import org.shypl.tool.utils.assistant.AssistantTask
import java.util.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestLivingWorker {
	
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
		
		fun runAll() {
			while (tasks.isNotEmpty()) {
				runNext()
			}
		}
	}
	
	@Test
	fun testDieImmediateWhenFree() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		
		assertTrue(worker.alive)
		worker.die()
		assertFalse(worker.alive, "Should be dead immediately if worker was free and execute() called work() synchronously")
	}
	
	@Test
	fun testDieAsyncWhenBusyFromOtherThread() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		
		assertTrue(worker.capture())
		assertTrue(worker.alive)
		
		val thread = Thread {
			worker.die()
		}
		thread.start()
		thread.join()
		
		assertTrue(worker.alive, "Should still be alive because worker is busy with other thread")
		
		worker.release()
		// Now worker is free, release() calls scheduleNextTask() which schedules nextTaskFn
		assertEquals(1, assistant.tasks.size)
		
		assistant.runNext() // nextTaskFn calls work(::die)
		assertFalse(worker.alive)
	}
	
	@Test
	fun testExecuteOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		worker.executeOnLive { counter.incrementAndGet() }
		assertEquals(1, counter.get())
		
		worker.die()
		
		worker.executeOnLive { counter.incrementAndGet() }
		assertEquals(1, counter.get(), "Should not execute if dead")
	}
	
	@Test
	fun testCaptureOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		
		assertTrue(worker.captureOnLive())
		worker.die()
		assertFalse(worker.alive)
		
		worker.release()
		
		assertFalse(worker.captureOnLive(), "Should not capture if dead")
	}
	
	@Test
	fun testAccessOrExecuteOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		// 1. Not accessible, worker free -> execute synchronously
		worker.accessOrExecuteOnLive { counter.incrementAndGet() }
		assertEquals(1, counter.get())
		
		// 2. Not accessible, worker busy -> queue
		worker.capture()
		worker.accessOrExecuteOnLive { counter.incrementAndGet() }
		assertEquals(1, counter.get(), "Should be queued")
		
		worker.release()
		assistant.runNext()
		assertEquals(2, counter.get())
		
		// 3. Accessible -> run immediately
		worker.withCaptureOnLive {
			worker.accessOrExecuteOnLive { counter.incrementAndGet() }
			assertEquals(3, counter.get())
		}
	}
	
	@Test
	fun testConcurrentExecuteOnLive() {
		val pool = Executors.newFixedThreadPool(10)
		val assistant = object : Assistant {
			override val stopped = false
			override fun execute(code: () -> Unit): Boolean {
				pool.execute(code)
				return true
			}
			
			override fun charge(code: () -> Unit): AssistantTask {
				pool.execute(code)
				return AssistantTask.DUMMY
			}
		}
		
		val worker = LivingWorker(assistant) { m, e -> println("Error: $m $e") }
		val totalTasks = 1000
		val counter = AtomicInteger(0)
		val latch = CountDownLatch(totalTasks)
		val stopLatch = CountDownLatch(1)
		
		try {
			repeat(totalTasks) { i ->
				pool.execute {
					if (i == totalTasks / 2) {
						worker.die()
						stopLatch.countDown()
					}
					worker.executeOnLive {
						counter.incrementAndGet()
					}
					latch.countDown()
				}
			}
			
			assertTrue(latch.await(5, TimeUnit.SECONDS), "Tasks should be submitted")
			assertTrue(stopLatch.await(1, TimeUnit.SECONDS), "Worker should be killed")
			
			// Wait for worker to finish queued tasks
			Thread.sleep(500)
			
			assertFalse(worker.alive)
			assertTrue(counter.get() <= totalTasks, "Counter should not exceed totalTasks")
			
			// Try one more task
			val prevCounter = counter.get()
			worker.executeOnLive { counter.incrementAndGet() }
			Thread.sleep(100)
			assertEquals(prevCounter, counter.get(), "No more tasks should run after die")
		}
		finally {
			pool.shutdownNow()
		}
	}
	
	@Test
	fun testSuspendExecuteOnLive() {
		val pool = Executors.newSingleThreadExecutor()
		val assistant = object : Assistant {
			override val stopped = false
			override fun execute(code: () -> Unit): Boolean {
				pool.execute(code)
				return true
			}
			
			override fun charge(code: () -> Unit): AssistantTask {
				pool.execute(code)
				return AssistantTask.DUMMY
			}
		}
		val worker = LivingWorker(assistant) { _, _ -> }
		val resultLatch = CountDownLatch(1)
		var result0 = ""
		
		try {
			suspend {
				worker.suspendExecuteOnLive { "hello" }
			}.startCoroutine(object : Continuation<String> {
				override val context: CoroutineContext = EmptyCoroutineContext
				override fun resumeWith(result: Result<String>) {
					result0 = result.getOrThrow()
					resultLatch.countDown()
				}
			})
			
			assertTrue(resultLatch.await(2, TimeUnit.SECONDS))
			assertEquals("hello", result0)
		}
		finally {
			pool.shutdownNow()
		}
	}
	
	@Test
	fun testSuspendExecuteOnLiveDead() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		worker.die()
		
		val resultLatch = CountDownLatch(1)
		var error: Throwable? = null
		
		suspend {
			worker.suspendExecuteOnLive { "fail" }
		}.startCoroutine(object : Continuation<String> {
			override val context: CoroutineContext = EmptyCoroutineContext
			override fun resumeWith(result: Result<String>) {
				error = result.exceptionOrNull()
				resultLatch.countDown()
			}
		})
		
		assertTrue(resultLatch.await(1, TimeUnit.SECONDS))
		assertTrue(error is IllegalStateException)
		assertEquals("Worker is dead", error?.message)
	}
	
	@Test
	fun testSuspendExecuteOnLiveDiedWhileQueued() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		
		// Occupy worker
		worker.capture()
		
		val resultLatch = CountDownLatch(1)
		var error: Throwable? = null
		
		suspend {
			worker.suspendExecuteOnLive { "fail" }
		}.startCoroutine(object : Continuation<String> {
			override val context: CoroutineContext = EmptyCoroutineContext
			override fun resumeWith(result: Result<String>) {
				error = result.exceptionOrNull()
				resultLatch.countDown()
			}
		})
		
		// Task is queued because worker is captured
		assertEquals(0, assistant.tasks.size, "Should be queued in worker, not assistant yet")
		
		worker.die()
		// die() called when busy -> execute(::die) scheduled
		// NO, die() calls execute(::die) which goes to queue.
		
		worker.release()
		// release calls scheduleNextTask()
		assertEquals(1, assistant.tasks.size)
		
		assistant.runNext() // runs die() task
		assertFalse(worker.alive)
		
		// nextTaskFn scheduled again
		assertEquals(1, assistant.tasks.size)
		assistant.runNext() // runs the suspended task
		
		assertTrue(resultLatch.await(1, TimeUnit.SECONDS))
		assertTrue(error is IllegalStateException, "Should fail because worker died while task was in queue")
		assertEquals("Worker is dead", error?.message)
	}
	
	@Test
	fun testConcurrentCaptureOnLive() {
		val pool = Executors.newFixedThreadPool(10)
		val assistant = object : Assistant {
			override val stopped = false
			override fun execute(code: () -> Unit): Boolean {
				pool.execute(code)
				return true
			}
			
			override fun charge(code: () -> Unit): AssistantTask {
				pool.execute(code)
				return AssistantTask.DUMMY
			}
		}
		val worker = LivingWorker(assistant) { _, _ -> }
		val iterations = 1000
		val successCaptures = AtomicInteger(0)
		val latch = CountDownLatch(iterations)
		
		try {
			repeat(iterations) {
				pool.execute {
					if (worker.captureOnLive()) {
						successCaptures.incrementAndGet()
						// Hold for a tiny bit
						Thread.yield()
						worker.release()
					}
					latch.countDown()
				}
			}
			
			assertTrue(latch.await(5, TimeUnit.SECONDS))
			assertTrue(successCaptures.get() > 0, "Should have some successful captures")
		}
		finally {
			pool.shutdownNow()
		}
	}
	
	@Test
	fun testDieDuringCaptureOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		
		// 1. Success capture
		assertTrue(worker.captureOnLive())
		
		// 2. Mock a situation where alive becomes false between checks in captureOnLive
		// Since I can't easily pause the method in the middle, I'll test the logic by calling it when it's already dead
		worker.die()
		assertFalse(worker.alive)
		
		worker.release()
		assistant.runNext() // finish die()
		
		assertFalse(worker.captureOnLive(), "Should not capture when dead")
	}
	
	@Test
	fun testAccessOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		// 1. Not accessible -> return false
		assertFalse(worker.accessOnLive { counter.incrementAndGet() })
		assertEquals(0, counter.get())
		
		// 2. Accessible and alive -> return true and run
		worker.withCaptureOnLive {
			assertTrue(worker.accessOnLive { counter.incrementAndGet() })
			assertEquals(1, counter.get())
		}
		
		// 3. Accessible but dead -> return false
		// This state is possible inside a task if someone called die()
		worker.execute {
			worker.die()
			assertFalse(worker.alive)
			assertFalse(worker.accessOnLive { counter.incrementAndGet() })
		}
		assertEquals(1, counter.get())
	}
	
	@Test
	fun testDeferOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		worker.deferOnLive { counter.incrementAndGet() }
		assertEquals(0, counter.get(), "Should be deferred")
		assertEquals(1, assistant.tasks.size)
		
		assistant.runNext()
		assertEquals(1, counter.get())
		
		worker.die()
		assistant.runAll() // Clear nextTaskFn
		
		worker.deferOnLive { counter.incrementAndGet() }
		assertEquals(0, assistant.tasks.size, "Should not defer if dead")
		assertEquals(1, counter.get())
	}
	
	@Test
	fun testWithCaptureOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		// 1. Successful capture and run
		assertTrue(worker.withCaptureOnLive { counter.incrementAndGet() })
		assertEquals(1, counter.get())
		
		assistant.runAll()
		assertFalse(worker.working)
		
		// 2. Failure to capture when dead
		worker.die()
		assertFalse(worker.withCaptureOnLive { counter.incrementAndGet() })
		assertEquals(1, counter.get())
	}
	
	@Test
	fun testAccessOrExecuteOnLiveTwoCallbacks() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val onAccessCounter = AtomicInteger(0)
		val onExecuteCounter = AtomicInteger(0)
		
		// 1. Not accessible -> execute
		worker.accessOrExecuteOnLive({ onAccessCounter.incrementAndGet() }, { onExecuteCounter.incrementAndGet() })
		assertEquals(0, onAccessCounter.get())
		assertEquals(1, onExecuteCounter.get(), "Execute synchronously if worker was free")
		assistant.runAll()
		assertFalse(worker.working)
		
		// 2. Accessible -> access
		assertTrue(worker.withCaptureOnLive {
			worker.accessOrExecuteOnLive({ onAccessCounter.incrementAndGet() }, { onExecuteCounter.incrementAndGet() })
			assertEquals(1, onAccessCounter.get())
			assertEquals(1, onExecuteCounter.get())
		})
		assistant.runAll()
		assertFalse(worker.working)
		
		// 3. Busy from other thread -> queue execute
		val threadLatch = CountDownLatch(1)
		val releaseLatch = CountDownLatch(1)
		Thread {
			worker.capture()
			threadLatch.countDown()
			releaseLatch.await()
			worker.release()
		}.start()
		
		assertTrue(threadLatch.await(1, TimeUnit.SECONDS))
		
		worker.accessOrExecuteOnLive({ onAccessCounter.incrementAndGet() }, { onExecuteCounter.incrementAndGet() })
		assertEquals(1, onAccessCounter.get())
		assertEquals(1, onExecuteCounter.get(), "Should be queued")
		
		releaseLatch.countDown()
		// Wait for nextTaskFn to be scheduled and run
		var attempts = 100
		while (assistant.tasks.isEmpty() && attempts-- > 0) Thread.sleep(10)
		
		assistant.runNext() // runs queued execute task
		assertEquals(1, onAccessCounter.get())
		assertEquals(2, onExecuteCounter.get())
	}
	
	@Test
	fun testAccessOrDeferOnLive() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		// 1. One callback: Not accessible -> defer
		worker.accessOrDeferOnLive { counter.incrementAndGet() }
		assertEquals(0, counter.get())
		assertEquals(1, assistant.tasks.size)
		assistant.runNext()
		assertEquals(1, counter.get())
		assistant.runAll()
		
		// 2. One callback: Accessible -> access
		assertTrue(worker.withCaptureOnLive {
			worker.accessOrDeferOnLive { counter.incrementAndGet() }
			assertEquals(2, counter.get())
		})
		assistant.runAll()
		
		// 3. Two callbacks: Not accessible -> defer
		val onAccessCounter = AtomicInteger(0)
		val onExecuteCounter = AtomicInteger(0)
		worker.accessOrDeferOnLive({ onAccessCounter.incrementAndGet() }, { onExecuteCounter.incrementAndGet() })
		assertEquals(0, onAccessCounter.get())
		assertEquals(0, onExecuteCounter.get())
		assertEquals(1, assistant.tasks.size)
		assistant.runNext()
		assertEquals(0, onAccessCounter.get())
		assertEquals(1, onExecuteCounter.get())
		assistant.runAll()
		
		// 4. Two callbacks: Accessible -> access
		assertTrue(worker.withCaptureOnLive {
			worker.accessOrDeferOnLive({ onAccessCounter.incrementAndGet() }, { onExecuteCounter.incrementAndGet() })
			assertEquals(1, onAccessCounter.get())
			assertEquals(1, onExecuteCounter.get())
		})
	}
	
	@Test
	fun testExecuteOnLiveDiedWhileQueued() {
		val assistant = MockAssistant()
		val worker = LivingWorker(assistant) { _, _ -> }
		val counter = AtomicInteger(0)
		
		worker.capture()
		worker.executeOnLive { counter.incrementAndGet() }
		
		worker.die() // called on the working thread: dies at once
		assertFalse(worker.alive)
		worker.release() // schedules nextTaskFn
		
		assertEquals(1, assistant.tasks.size)
		assistant.runNext() // runs executeOnLive task, but it checks alive again
		assertEquals(0, counter.get(), "Task should not run because worker died while it was in queue")
	}
}
