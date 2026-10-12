package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.ExecutorTemporalAssistant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Stress tests of [StorageKeeper]. The [Db] checks the invariants on every storage call: one live copy
 * of an entity, no save of a dead copy, saved values never go back (saves of an entity don't overlap and no stale
 * copy is saved). Every change is an increment of a counter, so lost changes show up as a difference of sums.
 */
class TestKeeperConcurrent {
	private class Counter(var value: Int)

	private class InjectedFailure : RuntimeException("Injected")

	private class Db {
		val values = ConcurrentHashMap<Int, Int>()
		val live = ConcurrentHashMap<Int, AtomicInteger>()
		val loads = AtomicInteger()
		val saves = AtomicInteger()
		val violations = ConcurrentLinkedQueue<String>()

		@Volatile var loadFailure = 0.0
		@Volatile var saveFailure = 0.0
		@Volatile var freeFailure = 0.0
		@Volatile var saveNanos = 20_000L
		@Volatile var loadNanos = 0L

		private fun inject(probability: Double) {
			if (probability > 0 && ThreadLocalRandom.current().nextDouble() < probability) throw InjectedFailure()
		}

		fun load(id: Int): Counter {
			if (loadNanos > 0) LockSupport.parkNanos(loadNanos)
			inject(loadFailure)
			loads.incrementAndGet()
			val copies = live.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
			if (copies != 1) violations.add("Entity $id has $copies live copies")
			return Counter(values[id] ?: 0)
		}

		fun save(id: Int, counter: Counter) {
			val copies = live[id]?.get()
			if (copies != 1) violations.add("Entity $id is saved with $copies live copies")
			val value = synchronized(counter) { counter.value }
			// a slow save: changes made meanwhile must not be lost
			if (saveNanos > 0) LockSupport.parkNanos(saveNanos)
			inject(saveFailure)
			saves.incrementAndGet()
			values.compute(id) { _, old ->
				if (old != null && old > value) violations.add("Entity $id save goes back: $old -> $value")
				value
			}
		}

		fun free(id: Int) {
			live.getValue(id).decrementAndGet()
			inject(freeFailure)
		}

		val total: Int
			get() = values.values.sum()

		val allFreed: Boolean
			get() = live.values.all { it.get() == 0 }
	}

	private enum class Op {
		CAPTURE,
		TOUCH_CAPTURE,

		/** Holds a session lease, or releases the held one. */
		SESSION,

		/** Changes the entity through the session lease, sometimes commits. */
		SESSION_CHANGE,
		GET,
		TOUCH,
		FLUSH,
		SAVE,
	}

	private val executors = ConcurrentLinkedQueue<ScheduledThreadPoolExecutor>()

	@AfterTest
	fun shutdownExecutors() {
		executors.forEach { it.shutdownNow() }
	}

	private inner class Fixture(lifetime: Duration, assistantThreads: Int = 4) {
		val db = Db()
		val errors = ConcurrentLinkedQueue<Pair<String, Throwable?>>()
		val executor = ScheduledThreadPoolExecutor(assistantThreads).apply { removeOnCancelPolicy = true }.also { executors.add(it) }
		private val errorHandler = ErrorHandler { message, error -> errors.add(message to error) }

		val keeper = StorageKeeper<Int, Counter>(
			ExecutorTemporalAssistant(executor, errorHandler), errorHandler, lifetime,
			load = db::load,
			save = db::save,
			free = { id, _ -> db.free(id) },
		)

		/** All changes made to entities. */
		val changes = AtomicInteger()

		/** Changes committed before [closing] was set, by id. */
		val committedBeforeClose = ConcurrentHashMap<Int, AtomicInteger>()

		@Volatile var closing = false

		fun change(counter: Counter) {
			synchronized(counter) { counter.value++ }
			changes.incrementAndGet()
		}

		fun committed(id: Int, count: Int) {
			// read after the commit: if not closing yet, the commit happened before close() started
			if (count != 0 && !closing) committedBeforeClose.computeIfAbsent(id) { AtomicInteger() }.addAndGet(count)
		}

		fun unexpectedErrors(heldOnClose: Boolean = false): List<String> {
			return errors
				.filterNot { (message, error) -> error is InjectedFailure || (heldOnClose && "held on close" in message) }
				.map { (message, error) -> "$message: $error" }
		}

		fun shutdownExecutor(timeout: Duration = 5.seconds): Boolean {
			executor.shutdown()
			return executor.awaitTermination(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
		}

		/**
		 * Checks what must hold after the keeper is closed with all leases released before.
		 */
		fun assertClosedConsistently() {
			assertTrue(changes.get() > 0, "Changes should be made")
			assertEquals(emptyList(), db.violations.toList())
			assertEquals(emptyList(), unexpectedErrors())
			assertEquals(changes.get(), db.total, "Changes are lost")
			assertTrue(db.allFreed, "All entities should be freed")
		}
	}

	/**
	 * A worker thread with its own session lease. Load failures (injected or caused by the close) are expected
	 * only if [tolerate] says so for the error.
	 */
	private inner class Worker(
		private val fixture: Fixture,
		private val ids: Int,
		private val ops: List<Op>,
		private val tolerate: (IllegalStateException) -> Boolean = { it.cause is InjectedFailure },
	) {
		private val keeper = fixture.keeper
		private var session: Lease<Counter>? = null
		private var sessionId = 0
		private var sessionChanges = 0

		fun step(random: ThreadLocalRandom) {
			val id = random.nextInt(ids)
			try {
				when (ops[random.nextInt(ops.size)]) {
					Op.CAPTURE        -> {
						keeper.capture(id) { fixture.change(it) }
						fixture.committed(id, 1)
					}

					Op.TOUCH_CAPTURE  -> {
						if (keeper.touchCapture(id) { fixture.change(it) }) fixture.committed(id, 1)
					}

					Op.SESSION        -> {
						val s = session
						if (s == null) {
							session = keeper.hold(id)
							sessionId = id
						}
						else {
							releaseSession(s)
						}
					}

					Op.SESSION_CHANGE -> session?.let {
						fixture.change(it.entity)
						sessionChanges += 1
						if (random.nextBoolean()) {
							it.commit()
							fixture.committed(sessionId, sessionChanges)
							sessionChanges = 0
						}
					}

					Op.GET            -> keeper.get(id).let { synchronized(it) { it.value } }
					Op.TOUCH          -> keeper.touch(id)
					Op.FLUSH          -> keeper.flush()
					Op.SAVE           -> keeper.save()
				}
			}
			catch (e: IllegalStateException) {
				if (!tolerate(e)) throw e
			}
		}

		private fun releaseSession(s: Lease<Counter>) {
			session = null
			s.release()
			fixture.committed(sessionId, sessionChanges)
			sessionChanges = 0
		}

		fun finish() {
			session?.let(::releaseSession)
		}
	}

	/**
	 * Runs [threads] workers for [iterations] steps each and releases their sessions. A random pause up to
	 * [pauseNanos] after each step lets entities become idle, so timers flush them while others access them.
	 */
	private fun Fixture.runWorkers(threads: Int, iterations: Int, ids: Int, ops: List<Op>, pauseNanos: Long = 0) {
		val failures = ConcurrentLinkedQueue<Throwable>()
		List(threads) {
			Thread {
				val worker = Worker(this, ids, ops)
				val random = ThreadLocalRandom.current()
				try {
					repeat(iterations) {
						worker.step(random)
						if (pauseNanos > 0) LockSupport.parkNanos(random.nextLong(pauseNanos))
					}
					worker.finish()
				}
				catch (e: Throwable) {
					failures.add(e)
				}
			}.apply { start() }
		}.forEach { it.join() }
		failures.firstOrNull()?.let { throw it }
	}

	private fun mixed(ids: Int, pauseNanos: Long = 0) {
		val fixture = Fixture(if (pauseNanos == 0L) 100.microseconds else (pauseNanos / 2).nanoseconds)
		fixture.runWorkers(threads = 8, iterations = if (pauseNanos == 0L) 4000 else 1500, ids = ids, ops = Op.entries, pauseNanos = pauseNanos)

		fixture.keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
		assertTrue(fixture.db.loads.get() > ids, "Entities should be flushed and reloaded during the test")
	}

	@Test
	fun `test mixed operations on a single entity`() {
		mixed(ids = 1)
	}

	@Test
	fun `test mixed operations on few entities`() {
		mixed(ids = 4)
	}

	@Test
	fun `test mixed operations on many entities`() {
		mixed(ids = 256)
	}
	
	@Test
	fun `test mixed operations with pauses on a single entity`() {
		mixed(ids = 1, pauseNanos = 100_000)
	}
	
	@Test
	fun `test mixed operations with pauses on few entities`() {
		mixed(ids = 4, pauseNanos = 100_000)
	}

	@Test
	fun `test storage failures don't lose changes`() {
		val fixture = Fixture(100.microseconds)
		fixture.db.loadFailure = 0.05
		fixture.db.saveFailure = 0.05
		fixture.db.freeFailure = 0.05
		fixture.runWorkers(threads = 8, iterations = 1500, ids = 8, ops = Op.entries, pauseNanos = 100_000)

		fixture.db.loadFailure = 0.0
		fixture.db.saveFailure = 0.0
		fixture.db.freeFailure = 0.0
		fixture.keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
		assertTrue(fixture.errors.any { it.second is InjectedFailure }, "Failures should be injected")
	}

	@Test
	fun `test timers alone flush all entities`() {
		val fixture = Fixture(50.microseconds)
		val ops = listOf(Op.CAPTURE, Op.TOUCH_CAPTURE, Op.SESSION, Op.SESSION_CHANGE, Op.GET, Op.TOUCH)
		fixture.runWorkers(threads = 8, iterations = 1500, ids = 16, ops = ops, pauseNanos = 200_000)

		// no explicit flush: every released entity must be flushed by its timer (none is lost or stuck)
		val deadline = System.nanoTime() + 5.seconds.inWholeNanoseconds
		while (!fixture.db.allFreed) {
			assertTrue(System.nanoTime() < deadline, "Entities are not flushed by timers: ${fixture.db.live.filterValues { it.get() != 0 }.keys}")
			LockSupport.parkNanos(1_000_000)
		}
		assertTrue(fixture.keeper.flush(), "Nothing is left after timers")
		assertTrue(fixture.db.loads.get() > 16, "Entities should be flushed by timers and reloaded during the test")

		fixture.keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
	}

	@Test
	fun `test save returns after committed changes are saved`() {
		val fixture = Fixture(100.microseconds)
		val keeper = fixture.keeper
		val ids = 4
		val checks = AtomicInteger()

		fun checkSaved(id: Int, value: Int) {
			keeper.save()
			val saved = fixture.db.values[id] ?: 0
			if (saved < value) fixture.db.violations.add("Entity $id: committed $value, but $saved is saved after save()")
			checks.incrementAndGet()
		}

		val threads = List(8) { n ->
			Thread {
				val random = ThreadLocalRandom.current()
				repeat(1000) {
					val id = random.nextInt(ids)
					when (n % 4) {
						// a session that changes and commits
						0    -> keeper.hold(id).use { session ->
							repeat(3) {
								val value = synchronized(session.entity) { ++session.entity.value }
								fixture.changes.incrementAndGet()
								session.commit()
								checkSaved(id, value)
							}
						}

						1    -> {
							var value = 0
							keeper.capture(id) { value = synchronized(it) { ++it.value } }
							fixture.changes.incrementAndGet()
							checkSaved(id, value)
						}

						// interference: flushes and reads
						2    -> keeper.flush()
						else -> keeper.get(id)
					}
				}
			}.apply { start() }
		}
		threads.forEach { it.join() }

		keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
		assertTrue(checks.get() > 0)
	}

	@Test
	fun `test racing release and commit of one lease`() {
		val fixture = Fixture(100.microseconds)
		val keeper = fixture.keeper
		val iterations = 2000
		val start = CyclicBarrier(3)
		val end = CyclicBarrier(3)
		val released = AtomicInteger()
		val refused = AtomicInteger()

		val lease = AtomicReference<Lease<Counter>>()

		val racers = List(2) { n ->
			Thread {
				repeat(iterations) {
					start.await()
					try {
						val l = lease.get()
						if (n == 1 && ThreadLocalRandom.current().nextBoolean()) {
							l.commit()
						}
						l.release()
						released.incrementAndGet()
					}
					catch (_: IllegalStateException) {
						refused.incrementAndGet()
					}
					end.await()
				}
			}.apply { start() }
		}

		repeat(iterations) { i ->
			lease.set(keeper.hold(i % 3).also { fixture.change(it.entity) })
			start.await()
			end.await()
		}
		racers.forEach { it.join() }

		assertEquals(iterations, released.get(), "Exactly one release per lease")
		assertEquals(iterations, refused.get())
		assertTrue(keeper.flush(), "Holds are balanced")
		keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
	}

	@Test
	fun `test racing holds and timer flushes of one entity`() {
		// the lifetime is zero: every release races with the timer flush
		val fixture = Fixture(Duration.ZERO)
		val keeper = fixture.keeper

		List(8) {
			Thread {
				val random = ThreadLocalRandom.current()
				repeat(3000) {
					keeper.capture(0) { fixture.change(it) }
					if (random.nextBoolean()) keeper.touch(0)
					// all threads pause at times: the entity becomes unheld and its timer flushes it
					LockSupport.parkNanos(random.nextLong(50_000))
				}
			}.apply { start() }
		}.forEach { it.join() }

		keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
		assertTrue(fixture.db.loads.get() > 1, "The entity should be flushed and reloaded")
	}

	@Test
	fun `test slow loads with many waiters`() {
		val fixture = Fixture(100.microseconds)
		fixture.db.loadNanos = 200_000
		fixture.runWorkers(threads = 16, iterations = 500, ids = 2, ops = Op.entries)
		
		fixture.keeper.close()
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
	}
	
	@Test
	fun `test close during concurrent use`() {
		val fixture = Fixture(100.microseconds)
		val stopped = CountDownLatch(1)
		val started = CountDownLatch(8)
		val failures = ConcurrentLinkedQueue<Throwable>()

		val workers = List(8) {
			Thread {
				val worker = Worker(fixture, 8, Op.entries) { fixture.closing }
				val random = ThreadLocalRandom.current()
				started.countDown()
				try {
					while (stopped.count != 0L) worker.step(random)
					worker.finish()
				}
				catch (e: Throwable) {
					failures.add(e)
				}
			}.apply { start() }
		}

		started.await()
		LockSupport.parkNanos(20_000_000)
		fixture.closing = true
		fixture.keeper.close()
		stopped.countDown()
		workers.forEach { it.join() }
		failures.firstOrNull()?.let { throw it }

		assertTrue(fixture.shutdownExecutor())
		assertEquals(emptyList(), fixture.db.violations.toList())
		assertEquals(emptyList(), fixture.unexpectedErrors(heldOnClose = true))
		assertTrue(fixture.db.allFreed, "All entities should be freed")
		assertTrue(fixture.committedBeforeClose.isNotEmpty(), "Changes should be committed before close")
		for ((id, count) in fixture.committedBeforeClose) {
			val saved = fixture.db.values[id] ?: 0
			assertTrue(saved >= count.get(), "Entity $id: ${count.get()} changes are committed before close, but $saved are saved")
		}
		for (id in 0 until 8) assertNull(fixture.keeper.touch(id))
	}

	@Test
	fun `test concurrent closes leave no entities and timers`() {
		// a long lifetime: a timer left planned would keep the executor from terminating
		val fixture = Fixture(10.seconds)
		val stopped = CountDownLatch(1)
		val failures = ConcurrentLinkedQueue<Throwable>()

		val workers = List(8) {
			Thread {
				val worker = Worker(fixture, 16, Op.entries - Op.FLUSH) { fixture.closing }
				val random = ThreadLocalRandom.current()
				try {
					while (stopped.count != 0L) worker.step(random)
					worker.finish()
				}
				catch (e: Throwable) {
					failures.add(e)
				}
			}.apply { start() }
		}

		LockSupport.parkNanos(20_000_000)
		fixture.closing = true
		val closers = List(3) {
			Thread {
				try {
					fixture.keeper.close()
				}
				catch (e: Throwable) {
					failures.add(e)
				}
			}.apply { start() }
		}
		closers.forEach { it.join() }
		stopped.countDown()
		workers.forEach { it.join() }
		failures.firstOrNull()?.let { throw it }

		assertTrue(fixture.shutdownExecutor(1.seconds), "No timers are left")
		assertEquals(emptyList(), fixture.db.violations.toList())
		assertEquals(emptyList(), fixture.unexpectedErrors(heldOnClose = true))
		assertTrue(fixture.db.allFreed, "All entities should be freed")
	}

	@Test
	fun `test close with storage failures can be repeated`() {
		val fixture = Fixture(100.microseconds)
		fixture.db.saveFailure = 0.3
		fixture.runWorkers(threads = 8, iterations = 1000, ids = 16, ops = Op.entries - Op.FLUSH)

		var attempts = 0
		while (true) {
			attempts += 1
			try {
				fixture.keeper.close()
				break
			}
			catch (e: IllegalStateException) {
				if (attempts == 100) fail("close() keeps failing", e)
			}
		}
		assertTrue(fixture.shutdownExecutor())
		fixture.assertClosedConsistently()
	}
}
