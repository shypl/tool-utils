package org.shypl.tool.utils.pool

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestArrayObjectPool {

	private class Allocator(
		var failClear: Boolean = false,
		val failDispose: Boolean = false
	) : ObjectAllocator<Int> {
		var produces = 0
		val cleared = mutableListOf<Int>()
		val disposed = mutableListOf<Int>()

		override fun produceInstance(): Int {
			return ++produces
		}

		override fun clearInstance(instance: Int) {
			cleared.add(instance)
			if (failClear) throw IllegalStateException("clear $instance")
		}

		override fun disposeInstance(instance: Int) {
			disposed.add(instance)
			if (failDispose) throw IllegalStateException("dispose $instance")
		}
	}

	@Test
	fun useReturnsInstanceOnNonLocalExit() {
		val pool = ArrayObjectPool(3, Allocator(), tracking = true)

		fun firstOrNull(): Int? {
			pool.use { return it }
		}
		assertEquals(1, firstOrNull())
		for (i in 0 until 3) {
			pool.use { if (i == 1) break }
		}
		assertEquals(0, pool.outstanding, "The instance is returned on return and break")
	}

	@Test
	fun capacity() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator)

		assertEquals(1, pool.take())
		assertEquals(2, pool.take())
		assertEquals(3, pool.take())
		assertEquals(4, pool.take())

		pool.back(1)
		pool.back(2)
		pool.back(3)
		pool.back(4)

		assertEquals(listOf(1, 2, 3), allocator.cleared, "Overflowing instance is not cleared")
		assertEquals(listOf(4), allocator.disposed)

		assertEquals(1, pool.take())
		assertEquals(2, pool.take())
		assertEquals(3, pool.take())
		assertEquals(5, pool.take())

		pool.back(1)
		pool.back(2)
		pool.back(3)
		pool.back(5)

		pool.clear()

		assertEquals(5, allocator.produces)
		assertEquals(6, allocator.cleared.size)
		assertEquals(listOf(4, 5, 1, 2, 3), allocator.disposed)

		assertEquals(6, pool.take(), "Pool is usable after clear")
	}

	@Test
	fun ringWrapsAround() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(2, allocator)

		repeat(10) {
			val a = pool.take()
			val b = pool.take()
			pool.back(b)
			pool.back(a)
			assertEquals(b, pool.take())
			assertEquals(a, pool.take())
			pool.back(a)
			pool.back(b)
		}
		assertEquals(2, allocator.produces)
		assertTrue(allocator.disposed.isEmpty())
	}

	@Test
	fun zeroCapacity() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(0, allocator)

		assertEquals(1, pool.take())
		assertEquals(2, pool.take())
		pool.back(1)
		pool.back(2)
		assertEquals(3, pool.take())
		pool.clear()
		pool.close()

		assertTrue(allocator.cleared.isEmpty())
		assertEquals(listOf(1, 2), allocator.disposed)
	}

	@Test
	fun negativeCapacity() {
		assertFailsWith<IllegalArgumentException> { ArrayObjectPool(-1, Allocator()) }
	}

	@Test
	fun backDisposesWhenClearFails() {
		val allocator = Allocator(failClear = true)
		val pool = ArrayObjectPool(3, allocator)

		val instance = pool.take()
		val error = assertFailsWith<IllegalStateException> { pool.back(instance) }
		assertEquals("clear 1", error.message)
		assertEquals(listOf(1), allocator.disposed)

		assertEquals(2, pool.take(), "Failed instance is not pooled")

		// The reserved slot is released: the pool can still hold `capacity` instances
		val healthy = ArrayObjectPool(1, Allocator())
		healthy.back(healthy.take())
		assertEquals(1, healthy.take())
	}

	@Test
	fun backSuppressesDisposeFailureAfterClearFailure() {
		val allocator = Allocator(failClear = true, failDispose = true)
		val pool = ArrayObjectPool(3, allocator)

		val error = assertFailsWith<IllegalStateException> { pool.back(pool.take()) }
		assertEquals("clear 1", error.message)
		assertEquals("dispose 1", error.suppressed.single().message)
	}

	@Test
	fun clearDisposesAllDespiteFailures() {
		val allocator = Allocator(failDispose = true)
		val pool = ArrayObjectPool(3, allocator)

		val instances = List(3) { pool.take() }
		instances.forEach(pool::back)

		val error = assertFailsWith<IllegalStateException> { pool.clear() }
		assertEquals("dispose 1", error.message)
		assertEquals(listOf("dispose 2", "dispose 3"), error.suppressed.map { it.message })
		assertEquals(listOf(1, 2, 3), allocator.disposed)

		assertEquals(4, pool.take(), "Pool is empty after clear")
	}

	@Test
	fun useReturnsOnSuccess() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator)

		assertEquals("1", pool.use { it.toString() })
		assertEquals(listOf(1), allocator.cleared)
		assertEquals(1, pool.take())
	}

	@Test
	fun useDiscardsOnFailure() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator)

		val error = assertFailsWith<IllegalArgumentException> {
			pool.use { throw IllegalArgumentException("code") }
		}
		assertEquals("code", error.message)
		assertTrue(allocator.cleared.isEmpty(), "Broken instance is not returned")
		assertEquals(listOf(1), allocator.disposed)
		assertEquals(2, pool.take())
	}

	@Test
	fun useKeepsOriginalErrorWhenDisposeFails() {
		val allocator = Allocator(failDispose = true)
		val pool = ArrayObjectPool(3, allocator)

		val error = assertFailsWith<IllegalArgumentException> {
			pool.use { throw IllegalArgumentException("code") }
		}
		assertEquals("code", error.message)
		assertEquals("dispose 1", error.suppressed.single().message)
	}

	@Test
	fun close() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator)

		val taken = pool.take()
		pool.back(pool.take())

		pool.close()
		assertEquals(listOf(2), allocator.disposed, "Idle instances are disposed")

		assertFailsWith<IllegalStateException> { pool.take() }

		pool.back(taken)
		assertEquals(listOf(2, 1), allocator.disposed, "Instance returned after close is disposed")
		assertEquals(listOf(2), allocator.cleared, "Instance returned after close is not cleared")

		pool.close()
		assertEquals(2, allocator.disposed.size)
	}

	@Test
	fun closeWithResource() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator)
		val closeable: java.io.Closeable = pool
		closeable.use {
			pool.back(pool.take())
		}
		assertEquals(listOf(1), allocator.disposed)
	}

	private class Stub {
		val using = AtomicBoolean(false)
		val disposed = AtomicBoolean(false)
	}

	private class StubAllocator : ObjectAllocator<Stub> {
		val produces = AtomicInteger()
		val clears = AtomicInteger()
		val disposes = AtomicInteger()

		override fun produceInstance(): Stub {
			produces.getAndIncrement()
			return Stub()
		}

		override fun clearInstance(instance: Stub) {
			check(!instance.disposed.get()) { "Clearing disposed instance" }
			clears.getAndIncrement()
		}

		override fun disposeInstance(instance: Stub) {
			check(!instance.disposed.getAndSet(true)) { "Double dispose" }
			disposes.getAndIncrement()
		}
	}

	@Test
	fun concurrent() {
		val allocator = StubAllocator()
		val uses = AtomicInteger()

		val tasks = 100
		val times = 10
		val pool = ArrayObjectPool(8, allocator, tracking = true)
		val executor = Executors.newFixedThreadPool(10)

		val futures = List(tasks) {
			executor.submit {
				repeat(times) {
					pool.use {
						assertFalse(it.using.getAndSet(true), "Instance is used concurrently")
						assertFalse(it.disposed.get(), "Instance is disposed")
						uses.getAndIncrement()
						Thread.sleep(Random.nextLong(0, 3))
						it.using.set(false)
					}
				}
			}
		}

		executor.shutdown()
		assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS), "Tasks completed in time")
		futures.forEach(Future<*>::get)
		assertEquals(0, pool.outstanding, "Outstanding")
		pool.close()

		val expectedUses = tasks * times

		assertEquals(expectedUses, uses.get(), "Uses")
		assertEquals(allocator.produces.get(), allocator.disposes.get(), "Creates and disposes")
		assertTrue(allocator.clears.get() <= expectedUses, "Clears")
		assertTrue(allocator.clears.get() >= expectedUses - allocator.produces.get(), "Clears")
	}

	@Test
	fun concurrentClose() {
		val allocator = StubAllocator()
		val pool = ArrayObjectPool(4, allocator, tracking = true)
		val threads = 8
		val executor = Executors.newFixedThreadPool(threads)
		val started = CountDownLatch(threads)

		val futures = List(threads) {
			executor.submit {
				started.countDown()
				while (true) {
					val instance = try {
						pool.take()
					}
					catch (_: IllegalStateException) {
						break
					}
					assertFalse(instance.disposed.get(), "Taken instance is disposed")
					pool.back(instance)
				}
			}
		}

		started.await()
		Thread.sleep(50)
		pool.close()

		executor.shutdown()
		assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS), "Tasks completed in time")
		futures.forEach(Future<*>::get)

		assertEquals(0, pool.outstanding, "Outstanding")
		assertEquals(allocator.produces.get(), allocator.disposes.get(), "Creates and disposes")
	}

	@Test
	fun trackingRejectsDoubleBack() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator, tracking = true)

		val instance = pool.take()
		pool.back(instance)
		assertFailsWith<IllegalStateException> { pool.back(instance) }
		assertFailsWith<IllegalStateException> { pool.discard(instance) }

		assertEquals(listOf(1), allocator.cleared, "Rejected instance is untouched")
		assertTrue(allocator.disposed.isEmpty(), "Rejected instance is untouched")
		assertEquals(1, pool.take())
		assertEquals(2, pool.take(), "Instance is pooled once")
	}

	@Test
	fun trackingRejectsForeignInstance() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator, tracking = true)

		assertFailsWith<IllegalStateException> { pool.back(42) }
		assertFailsWith<IllegalStateException> { pool.discard(42) }
		assertTrue(allocator.cleared.isEmpty())
		assertTrue(allocator.disposed.isEmpty())
	}

	@Test
	fun trackingRevealsLeaks() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator, tracking = true)

		val a = pool.take()
		val b = pool.take()
		assertEquals(2, pool.outstanding)

		pool.back(a)
		assertEquals(1, pool.outstanding)

		val trace = pool.outstandingTraces().single()
		assertTrue(trace.stackTrace.any { it.methodName == "trackingRevealsLeaks" }, "Trace points to take call site")

		pool.discard(b)
		assertEquals(0, pool.outstanding)
		assertTrue(pool.outstandingTraces().isEmpty())
	}

	@Test
	fun trackingSurvivesClose() {
		val allocator = Allocator()
		val pool = ArrayObjectPool(3, allocator, tracking = true)

		val instance = pool.take()
		pool.close()
		assertEquals(1, pool.outstanding)

		pool.back(instance)
		assertEquals(0, pool.outstanding)
		assertEquals(listOf(1), allocator.disposed)
		assertFailsWith<IllegalStateException> { pool.back(instance) }
	}

	@Test
	fun trackingWhenClearFails() {
		val allocator = Allocator(failClear = true)
		val pool = ArrayObjectPool(3, allocator, tracking = true)

		val instance = pool.take()
		assertFailsWith<IllegalStateException> { pool.back(instance) }
		assertEquals(0, pool.outstanding, "Disposed instance is not outstanding")
		assertFailsWith<IllegalStateException> { pool.back(instance) }
		assertEquals(listOf(1), allocator.disposed)
	}

	@Test
	fun trackingDisabled() {
		val pool = ArrayObjectPool(3, Allocator())

		assertFailsWith<IllegalStateException> { pool.outstanding }
		assertFailsWith<IllegalStateException> { pool.outstandingTraces() }
	}
}
