package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.ExecutorTemporalAssistant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.microseconds

class TestKeeperConcurrent {
	private class Counter(var value: Int)

	@Test
	fun `test no lost changes under concurrent access and flushes`() {
		val threads = 8
		val iterations = 5000
		val ids = 4

		val errors = ConcurrentLinkedQueue<String>()
		val errorHandler = ErrorHandler { message, error -> errors.add("$message: $error") }
		val executor = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }

		val db = ConcurrentHashMap<Int, Int>()
		val live = ConcurrentHashMap<Int, AtomicInteger>()
		val loads = AtomicInteger()

		val keeper = StorageKeeper<Int, Counter>(
			ExecutorTemporalAssistant(executor, errorHandler), errorHandler, 100.microseconds,
			load = { id ->
				loads.incrementAndGet()
				val copies = live.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
				if (copies != 1) errors.add("Entity $id has $copies live copies")
				Counter(db[id] ?: 0)
			},
			save = { id, counter ->
				val value = synchronized(counter) { counter.value }
				// a slow save: changes made meanwhile must not be lost
				LockSupport.parkNanos(20_000)
				db[id] = value
			},
			free = { id, _ -> live.getValue(id).decrementAndGet() },
		)

		val increments = AtomicInteger()
		val workers = List(threads) {
			Thread {
				val random = ThreadLocalRandom.current()
				repeat(iterations) {
					val id = random.nextInt(ids)
					when (random.nextInt(4)) {
						0    -> keeper.touchCapture(id) {
							synchronized(it) { it.value++ }
							increments.incrementAndGet()
						}
						1    -> keeper.get(id)
						2    -> keeper.flush()
						else -> keeper.capture(id) {
							synchronized(it) { it.value++ }
							increments.incrementAndGet()
						}
					}
				}
			}.apply { start() }
		}
		workers.forEach { it.join() }

		val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
		while (!keeper.flush()) {
			assertTrue(System.nanoTime() < deadline, "Keeper is not flushed")
			Thread.yield()
		}
		executor.shutdown()
		assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))

		assertEquals(emptyList(), errors.toList())
		assertEquals(increments.get(), db.values.sum(), "Changes are lost")
		assertTrue(live.values.all { it.get() == 0 }, "All entities should be freed")
		assertTrue(loads.get() > ids, "Entities should be flushed and reloaded during the test")
	}
}
