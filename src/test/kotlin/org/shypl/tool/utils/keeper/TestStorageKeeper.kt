package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.ExecutorTemporalAssistant
import org.shypl.tool.utils.assistant.TemporalAssistant
import java.util.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TestStorageKeeper {
	private class MockAssistant : TemporalAssistant {
		val tasks = Collections.synchronizedList(mutableListOf<() -> Unit>())
		private var _cancelCount = 0
		val cancelCount get() = _cancelCount
		
		override fun schedule(delay: Long, unit: TimeUnit, code: () -> Unit): Cancelable {
			tasks.add(code)
			return object : Cancelable {
				override fun cancel() {
					synchronized(this@MockAssistant) {
						_cancelCount++
					}
				}
			}
		}
		
		override fun schedule(delayMillis: Int, code: () -> Unit): Cancelable = schedule(delayMillis.toLong(), TimeUnit.MILLISECONDS, code)
		override fun repeat(delayMillis: Int, code: () -> Unit): Cancelable = Cancelable.DUMMY
		override fun repeat(delay: Long, unit: TimeUnit, code: () -> Unit): Cancelable = Cancelable.DUMMY
		override fun execute(code: () -> Unit) = Unit
		override fun charge(code: () -> Unit): Cancelable = Cancelable.DUMMY
	}
	
	private class MockStorage : Storage<String, String> {
		val loaded = Collections.synchronizedList(mutableListOf<String>())
		val saved = Collections.synchronizedList(mutableListOf<String>())
		val freed = Collections.synchronizedList(mutableListOf<String>())
		var failLoad: Throwable? = null
		var failSave: Throwable? = null
		var failFree: Throwable? = null
		
		override fun loadEntity(id: String): String {
			failLoad?.let { throw it }
			loaded.add(id)
			return "entity-$id"
		}
		
		override fun saveEntity(id: String, entity: String) {
			failSave?.let { throw it }
			saved.add(id)
		}
		
		override fun freeEntity(id: String, entity: String) {
			failFree?.let { throw it }
			freed.add(id)
		}
	}
	
	private class MockErrorHandler : ErrorHandler {
		val errors = Collections.synchronizedList(mutableListOf<Pair<String, Throwable?>>())
		override fun handleError(message: String, error: Throwable?) {
			errors.add(message to error)
		}
	}
	
	@Test
	fun testBasic() {
		val assistant = MockAssistant()
		val storage = MockStorage()
		val keeper = StorageKeeper(assistant, 10, TimeUnit.MILLISECONDS, { m, e -> println("ERROR: $m, $e") }, storage)
		
		val entity = keeper.get("1")
		assertEquals("entity-1", entity)
		assertEquals(1, storage.loaded.size)
		assertEquals(1, assistant.tasks.size)
		
		assistant.tasks.last().invoke()
		assertEquals(1, storage.saved.size)
		assertEquals(1, storage.freed.size)
		
		// After flush, it should be gone from keeper
		assertNull(keeper.touch("1"))
	}
	
	@Test
	fun testPrematureFlushReproduction() {
		val assistant = MockAssistant()
		val storage = MockStorage()
		val keeper = StorageKeeper(assistant, 10, TimeUnit.MILLISECONDS, { m, e -> println("ERROR: $m, $e") }, storage)
		
		// 1. Initial load (it will schedule task T1)
		keeper.get("1")
		assertEquals(1, assistant.tasks.size)
		val t1 = assistant.tasks[0]
		
		// 2. Touch it to reschedule (it will cancel T1 and schedule task T2)
		keeper.get("1")
		assertEquals(2, assistant.tasks.size)
		val t2 = assistant.tasks[1]
		assertTrue(t1 !== t2)
		assertEquals(1, assistant.cancelCount)
		
		// 3. Trigger T1 (the old one) - it should do nothing because it's no longer current
		t1.invoke()
		
		// 4. Verify T1 did NOT remove the entity
		assertEquals(0, storage.saved.size, "T1 should NOT have saved the entity")
		assertEquals(0, storage.freed.size, "T1 should NOT have freed the entity")
		assertEquals(1, assistant.cancelCount, "T1 should NOT have canceled T2")
		
		// 5. Trigger T2 (the current one)
		t2.invoke()
		
		// 6. Check if entity is now gone
		assertEquals(1, storage.saved.size, "T2 should have saved the entity")
		assertEquals(1, storage.freed.size, "T2 should have freed the entity")
		assertNull(keeper.touch("1"), "Entity should be gone after current flusher T2 runs")
	}
	
	@Test
	fun testErrorOnLoad() {
		val storage = MockStorage()
		val errorHandler = MockErrorHandler()
		val keeper = StorageKeeper(MockAssistant(), 10, TimeUnit.MILLISECONDS, errorHandler, storage)
		
		storage.failLoad = RuntimeException("Load error")
		assertFailsWith<RuntimeException> { keeper.get("1") }
		assertEquals(1, errorHandler.errors.size)
		assertTrue(errorHandler.errors[0].first.contains("Fail to load entity"))
	}
	
	@Test
	fun testErrorOnSave() {
		val assistant = MockAssistant()
		val storage = MockStorage()
		val errorHandler = MockErrorHandler()
		val keeper = StorageKeeper(assistant, 10, TimeUnit.MILLISECONDS, errorHandler, storage)
		
		keeper.get("1")
		storage.failSave = RuntimeException("Save error")
		assistant.tasks.last().invoke()
		
		assertEquals(1, errorHandler.errors.size)
		assertTrue(errorHandler.errors[0].first.contains("Fail to flush entity"))
		// Entity should still be freed even if save fails
		assertEquals(1, storage.freed.size)
		assertNull(keeper.touch("1"))
	}
	
	@Test
	fun testErrorOnFree() {
		val assistant = MockAssistant()
		val storage = MockStorage()
		val errorHandler = MockErrorHandler()
		val keeper = StorageKeeper(assistant, 10, TimeUnit.MILLISECONDS, errorHandler, storage)
		
		keeper.get("1")
		storage.failFree = RuntimeException("Free error")
		assistant.tasks.last().invoke()
		
		assertEquals(1, errorHandler.errors.size)
		assertTrue(errorHandler.errors[0].first.contains("Fail to free entity"))
		assertNull(keeper.touch("1"))
	}
	
	@Test
	fun testHoldRelease() {
		val assistant = MockAssistant()
		val storage = MockStorage()
		val keeper = StorageKeeper(assistant, 10, TimeUnit.MILLISECONDS, { _, _ -> }, storage)
		
		keeper.hold("1")
		assertEquals(0, assistant.tasks.size) // No flush scheduled while held
		
		keeper.get("1") // touch while held
		assertEquals(0, assistant.tasks.size)
		
		keeper.release("1")
		assertEquals(1, assistant.tasks.size) // Flush scheduled after release
		
		keeper.hold("1")
		assertEquals(1, assistant.cancelCount) // Flush canceled on hold
	}
	
	@Test
	fun testFlushManual() {
		val storage = MockStorage()
		val keeper = StorageKeeper(MockAssistant(), 10, TimeUnit.MILLISECONDS, { _, _ -> }, storage)
		
		keeper.get("1")
		keeper.get("2")
		assertEquals(2, storage.loaded.size)
		
		assertTrue(keeper.flush())
		assertEquals(2, storage.saved.size)
		assertEquals(2, storage.freed.size)
		assertTrue(keeper.flush()) // Second flush should also return true
	}
	
	@Test
	fun testConcurrentHoldRelease() {
		val assistant = ExecutorTemporalAssistant(Executors.newSingleThreadScheduledExecutor()) { _, _ -> }
		val storage = MockStorage()
		val keeper = StorageKeeper(assistant, 100, TimeUnit.MILLISECONDS, { _, _ -> }, storage)
		
		val threads = 10
		val iterations = 500
		val latch = CountDownLatch(threads)
		
		repeat (threads) {
			Thread {
				try {
					repeat (iterations) {
						keeper.hold("1")
						keeper.release("1")
					}
				}
				finally {
					latch.countDown()
				}
			}.start()
		}
		
		assertTrue(latch.await(10, TimeUnit.SECONDS))
		
		// After all releases, holds should be 0.
		// Wait for flusher or call flush manually
		Thread.sleep(300)
		
		assertTrue(keeper.flush(), "Should be empty after flush")
		assertEquals(1, storage.loaded.size)
		assertTrue(storage.saved.size >= 1)
		assertEquals(1, storage.freed.size)
	}
}
