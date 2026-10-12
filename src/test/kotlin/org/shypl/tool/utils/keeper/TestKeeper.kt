package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.AssistantTask
import org.shypl.tool.utils.assistant.TemporalAssistant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class TestKeeper {
	class TestEntity(val id: Int, var data: String = "init")

	class ControlledStorage {
		val loadCount = AtomicInteger()
		val saveCount = AtomicInteger()
		val freeCount = AtomicInteger()

		@Volatile var onLoadStart = CountDownLatch(0)
		@Volatile var onSaveStart = CountDownLatch(0)
		@Volatile var onFreeStart = CountDownLatch(0)
		@Volatile var loadBlock = CountDownLatch(0)
		@Volatile var saveBlock = CountDownLatch(0)
		@Volatile var freeBlock = CountDownLatch(0)
		@Volatile var loadError: Throwable? = null
		@Volatile var saveError: ((Int) -> Throwable?)? = null

		fun load(id: Int): TestEntity {
			loadCount.incrementAndGet()
			onLoadStart.countDown()
			loadBlock.await()
			loadError?.let { throw it }
			return TestEntity(id)
		}

		fun save(id: Int, @Suppress("unused") entity: TestEntity) {
			saveCount.incrementAndGet()
			onSaveStart.countDown()
			saveBlock.await()
			saveError?.invoke(id)?.let { throw it }
		}

		fun free(@Suppress("unused") id: Int, @Suppress("unused") entity: TestEntity) {
			freeCount.incrementAndGet()
			onFreeStart.countDown()
			freeBlock.await()
		}
	}

	/**
	 * Runs [block] on a new thread; [join] returns its result or rethrows its error.
	 */
	class Async<T>(block: () -> T) {
		@Volatile private var result: Result<T>? = null

		val thread = Thread { result = runCatching(block) }.apply { start() }

		fun join(): T {
			thread.join(5000)
			assertFalse(thread.isAlive, "Thread hangs")
			return result!!.getOrThrow()
		}

		fun failure(): Throwable {
			thread.join(5000)
			assertFalse(thread.isAlive, "Thread hangs")
			return result!!.exceptionOrNull() ?: fail("Failure expected")
		}

		/**
		 * Waits until the thread waits for the keeper (a timed wait, unlike the untimed blocks of [ControlledStorage]).
		 */
		fun awaitKeeperWaiting() {
			val deadline = System.nanoTime() + 2.seconds.inWholeNanoseconds
			while (thread.state != Thread.State.TIMED_WAITING) {
				assertTrue(System.nanoTime() < deadline, "Thread doesn't wait")
				Thread.onSpinWait()
			}
		}
	}

	/**
	 * Keeps scheduled code until [fireDue] runs it by the [time] (never runs code inside the call).
	 */
	class TimedAssistant(time: TestTimeSource) : TemporalAssistant {
		private val origin = time.markNow()
		override val stopped = false

		@Volatile var refuse = false
		val tasks = CopyOnWriteArrayList<Task>()

		class Task(val due: Duration, val code: () -> Unit) : AssistantTask {
			override val scheduled = true
			@Volatile var canceled = false
			override fun cancel() {
				canceled = true
			}
		}

		val active: Int
			get() = tasks.count { !it.canceled }

		override fun schedule(delay: Duration, code: () -> Unit): AssistantTask {
			if (refuse) return AssistantTask.DUMMY
			return Task(origin.elapsedNow() + delay, code).also { tasks.add(it) }
		}

		override fun repeat(delay: Duration, code: () -> Unit): AssistantTask = fail("Unexpected repeat")
		override fun execute(code: () -> Unit): Boolean = fail("Unexpected execute")
		override fun charge(code: () -> Unit): AssistantTask = fail("Unexpected charge")

		/**
		 * Runs the due tasks, including those they schedule if due.
		 */
		fun fireDue() {
			while (true) {
				val now = origin.elapsedNow()
				val task = tasks.firstOrNull { it.due <= now } ?: break
				tasks.remove(task)
				if (!task.canceled) task.code()
			}
		}
	}

	private val lifetime = 100.milliseconds
	private val time = TestTimeSource()
	private lateinit var assistant: TimedAssistant
	private lateinit var storage: ControlledStorage
	private lateinit var keeper: StorageKeeper<Int, TestEntity>
	private val errors = ConcurrentLinkedQueue<Pair<String, Throwable?>>()
	private val errorHandler = ErrorHandler { message, error -> errors.add(message to error) }

	@BeforeTest
	fun setup() {
		assistant = TimedAssistant(time)
		storage = ControlledStorage()
		keeper = StorageKeeper(
			assistant = assistant,
			errorHandler = errorHandler,
			lifetime = lifetime,
			load = { storage.load(it) },
			save = { id, e -> storage.save(id, e) },
			free = { id, e -> storage.free(id, e) },
			loadLimit = 500.milliseconds,
			timeSource = time,
		)
	}

	private fun advance(duration: Duration) {
		time += duration
		assistant.fireDue()
	}

	private fun change(id: Int, data: String) {
		keeper.capture(id) { it.data = data }
	}

	/**
	 * Advances the time by [lifetime] and fires the timers on another thread; waits until it blocks in the save.
	 */
	private fun startBlockedSave(): Async<Unit> {
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		time += lifetime
		val flush = Async { assistant.fireDue() }
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS), "Save should start")
		return flush
	}

	/**
	 * Advances the time by [lifetime] and fires the timers on another thread; waits until it blocks in the free.
	 */
	private fun startBlockedFree(): Async<Unit> {
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)
		time += lifetime
		val flush = Async { assistant.fireDue() }
		assertTrue(storage.onFreeStart.await(2, TimeUnit.SECONDS), "Free should start")
		return flush
	}

	/**
	 * Starts a load of the entity 1 on another thread and waits until it blocks in the load.
	 */
	private fun startBlockedLoad(): Async<TestEntity> {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)
		val load = Async { keeper.get(1) }
		assertTrue(storage.onLoadStart.await(2, TimeUnit.SECONDS), "Load should start")
		return load
	}

	private fun Async<*>.awaitState(state: Thread.State) {
		val deadline = System.nanoTime() + 2.seconds.inWholeNanoseconds
		while (thread.state != state) {
			assertTrue(System.nanoTime() < deadline, "Thread doesn't reach $state")
			Thread.onSpinWait()
		}
	}

	@Test
	fun `test held entity has no timer and is flushed after release`() {
		val lease = keeper.hold(1)
		assertSame(lease.entity, keeper.get(1))
		assertSame(lease.entity, keeper.touch(1))
		advance(lifetime * 3)
		assertEquals(0, assistant.tasks.size, "No timers for a held entity")

		lease.release()
		assertEquals(1, assistant.active)
		advance(lifetime - 1.milliseconds)
		assertEquals(0, storage.freeCount.get())

		advance(1.milliseconds)
		assertNull(keeper.touch(1))
		assertEquals(1, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test hold again keeps entity and stale timer does nothing`() {
		val first = keeper.hold(1)
		val entity = first.entity
		first.release()
		advance(lifetime / 2)

		val second = keeper.hold(1)
		assertSame(entity, second.entity)
		advance(lifetime)
		assertEquals(0, assistant.active, "The stale timer fired and did nothing")
		assertEquals(0, storage.freeCount.get())
		assertEquals(1, storage.loadCount.get())

		second.release()
		advance(lifetime)
		assertNull(keeper.touch(1))
		assertEquals(1, storage.saveCount.get())
	}

	@Test
	fun `test release before stale timer fires replans it`() {
		keeper.hold(1).release()
		advance(lifetime / 2)
		keeper.hold(1).release()
		assertEquals(1, assistant.active, "The pending timer is reused")

		advance(lifetime / 2)
		assertEquals(0, storage.freeCount.get(), "Replanned for the rest of the time")
		assertEquals(1, assistant.active)

		advance(lifetime / 2)
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test read of unheld entity postpones flush and doesn't save`() {
		keeper.get(1)
		assertEquals(1, assistant.active)
		advance(lifetime / 2)
		keeper.get(1)
		advance(lifetime / 2)
		assertEquals(0, storage.freeCount.get())

		advance(lifetime / 2)
		assertEquals(1, storage.freeCount.get())
		assertEquals(0, storage.saveCount.get(), "A read entity is not saved")
	}

	@Test
	fun `test lease misuse`() {
		val lease = keeper.hold(1)
		lease.release()
		assertFailsWith<IllegalStateException> { lease.entity }
		assertFailsWith<IllegalStateException> { lease.release() }
		assertFailsWith<IllegalStateException> { lease.commit() }

		val other = keeper.hold(1)
		assertNotNull(other.entity, "A misused lease doesn't break others")
		other.release()
	}

	@Test
	fun `test commit keeps hold and makes changes saved`() {
		val session = keeper.hold(1)
		session.entity.data = "a"
		keeper.save()
		assertEquals(0, storage.saveCount.get(), "Not committed yet")

		session.commit()
		keeper.save()
		keeper.save()
		assertEquals(1, storage.saveCount.get())
		assertNotNull(keeper.touch(1))

		session.entity.data = "b"
		session.commit()
		advance(lifetime * 2)
		assertEquals(1, storage.saveCount.get(), "Committed changes of a held entity are not flushed by timers")
		assertEquals(0, assistant.tasks.size)

		session.release()
		assertTrue(keeper.flush())
		assertEquals(2, storage.saveCount.get())
	}

	@Test
	fun `test commit during save makes entity saved again`() {
		val session = keeper.hold(1)
		session.commit()
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		val save = Async { keeper.save() }
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))

		session.entity.data = "b"
		session.commit()
		storage.saveBlock.countDown()
		save.join()
		assertEquals(1, storage.saveCount.get())

		keeper.save()
		assertEquals(2, storage.saveCount.get())
		session.release()
	}

	@Test
	fun `test commit after close does nothing`() {
		val session = keeper.hold(1)
		keeper.close()
		session.commit()
		session.release()
		assertEquals(1, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test capture and touchCapture`() {
		assertFalse(keeper.touchCapture(1) { fail() })
		change(1, "a")
		assertTrue(keeper.touchCapture(1) { it.data += "b" })
		assertEquals("ab", keeper.get(1).data)

		val error = assertFailsWith<IllegalArgumentException> { keeper.capture(1) { throw IllegalArgumentException() } }
		assertTrue(error.suppressed.isEmpty())
		assertTrue(keeper.flush(), "All leases are released")
		assertEquals(1, storage.saveCount.get())
	}

	@Test
	fun `test save saves only committed changes`() {
		val session = keeper.hold(1)
		keeper.save()
		assertEquals(0, storage.saveCount.get(), "No lease is released yet")

		change(1, "a")
		keeper.save()
		keeper.save()
		assertEquals(1, storage.saveCount.get())
		assertNotNull(keeper.touch(1))
		session.release()
	}

	@Test
	fun `test release during save keeps entity`() {
		change(1, "a")
		val flush = startBlockedSave()

		change(1, "b")
		storage.saveBlock.countDown()
		flush.join()
		assertNotNull(keeper.touch(1))
		assertEquals(0, storage.freeCount.get())

		advance(lifetime)
		assertNull(keeper.touch(1))
		assertEquals(2, storage.saveCount.get())
	}

	@Test
	fun `test read during save keeps entity`() {
		change(1, "a")
		val flush = startBlockedSave()

		keeper.get(1)
		storage.saveBlock.countDown()
		flush.join()
		assertEquals(0, storage.freeCount.get())
		assertEquals(1, assistant.active)

		advance(lifetime)
		assertEquals(1, storage.freeCount.get())
		assertEquals(1, storage.saveCount.get(), "Unchanged since the save")
	}

	@Test
	fun `test save waits for save in progress`() {
		change(1, "a")
		val flush = startBlockedSave()
		change(1, "b")

		val save = Async { keeper.save() }
		save.awaitState(Thread.State.WAITING)
		assertEquals(1, storage.saveCount.get())

		storage.saveBlock.countDown()
		flush.join()
		save.join()
		assertEquals(2, storage.saveCount.get(), "save() must save the changes made during the save in progress")
	}

	@Test
	fun `test flush`() {
		keeper.get(1)
		change(2, "a")
		val held = keeper.hold(3)
		change(3, "b")

		assertFalse(keeper.flush())
		assertEquals(2, storage.saveCount.get())
		assertNull(keeper.touch(1))
		assertNull(keeper.touch(2))
		assertNotNull(keeper.touch(3))
		assertEquals(0, assistant.active, "Timers are canceled")

		held.release()
		assertTrue(keeper.flush())
		assertEquals(3, storage.saveCount.get(), "The release commits the changes")
		assertEquals(3, storage.freeCount.get())
	}

	@Test
	fun `test concurrent load`() {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)

		val loads = List(10) { i -> Async { if (i % 2 == 0) keeper.get(1) else keeper.hold(1).entity } }
		assertTrue(storage.onLoadStart.await(2, TimeUnit.SECONDS))
		storage.loadBlock.countDown()

		val entities = loads.map { it.join() }
		assertEquals(1, storage.loadCount.get())
		entities.forEach { assertSame(entities[0], it) }
	}

	@Test
	fun `test load failure is thrown to waiters and not repeated`() {
		storage.loadError = RuntimeException("DB")
		val load = startBlockedLoad()
		val waiter = Async { keeper.hold(1) }
		waiter.awaitKeeperWaiting()

		storage.loadBlock.countDown()
		assertEquals("DB", load.failure().cause?.message)
		assertEquals("DB", waiter.failure().cause?.message)
		assertEquals(1, storage.loadCount.get())

		storage.loadError = null
		assertNotNull(keeper.get(1))
		assertEquals(2, storage.loadCount.get())
	}

	@Test
	fun `test load timeout`() {
		val load = startBlockedLoad()

		val error = assertFailsWith<IllegalStateException> { keeper.hold(1) }
		assertTrue(error.message!!.contains("load timeout"))
		assertNull(keeper.touch(1))
		assertNull(keeper.touchHold(1))

		storage.loadBlock.countDown()
		load.join()
	}

	@Test
	fun `test access during free waits and reloads`() {
		val old = keeper.get(1)
		val flush = startBlockedFree()

		assertNull(keeper.touch(1))
		val getter = Async { keeper.get(1) }
		getter.awaitKeeperWaiting()

		storage.freeBlock.countDown()
		flush.join()
		assertTrue(getter.join() !== old)
		assertEquals(2, storage.loadCount.get())
	}

	@Test
	fun `test save failure is reported and retried after lifetime`() {
		var fail = true
		storage.saveError = { if (fail) RuntimeException("IO").also { fail = false } else null }
		change(1, "a")

		advance(lifetime)
		assertEquals(1, errors.size)
		assertTrue(errors.peek().first.contains("save failed"))
		assertEquals(0, storage.freeCount.get())
		assertEquals(1, assistant.active)

		advance(lifetime)
		assertEquals(2, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test free failure removes entity`() {
		val failing = StorageKeeper<Int, TestEntity>(
			assistant, errorHandler, lifetime,
			load = { TestEntity(it) },
			save = { _, _ -> },
			free = { _, _ -> throw RuntimeException("Free") },
		)

		failing.get(1)
		assertTrue(failing.flush())
		assertTrue(errors.single().first.contains("free failed"))
	}

	@Test
	fun `test refused timer is reported`() {
		assistant.refuse = true
		keeper.hold(1).release()
		assertTrue(errors.single().first.contains("flush is not planned"))

		assistant.refuse = false
		keeper.hold(1).release()
		assertEquals(1, assistant.active, "A later release plans the timer again")
		advance(lifetime)
		assertNull(keeper.touch(1))
	}

	@Test
	fun `test close saves and frees all, held ones too`() {
		keeper.get(1)
		change(2, "a")
		val held = keeper.hold(3)
		keeper.hold(4).release()
		val reheld = keeper.hold(4)
		
		keeper.close()
		assertEquals(0, assistant.active, "No timers are left")
		for (id in 1..4) assertNull(keeper.touch(id))
		assertEquals(3, storage.saveCount.get(), "Changed and held entities are saved")
		assertEquals(4, storage.freeCount.get())
		assertEquals(2, errors.size)
		assertTrue(errors.all { it.first.contains("held on close") })
		
		assertFailsWith<IllegalStateException> { keeper.get(5) }
		assertFailsWith<IllegalStateException> { keeper.hold(1) }
		assertNull(keeper.touchHold(1))
		
		held.release()
		reheld.release()
		assertFailsWith<IllegalStateException> { held.release() }
		keeper.close()
		assertEquals(3, storage.saveCount.get())
		assertEquals(4, storage.freeCount.get())
	}
	
	@Test
	fun `test close saves again after release during save`() {
		val lease = keeper.hold(1)
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		val close = Async { keeper.close() }
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))
		
		lease.entity.data = "b"
		lease.release()
		storage.saveBlock.countDown()
		close.join()
		
		assertEquals(2, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get())
		assertTrue(errors.single().first.contains("held on close"))
	}
	
	@Test
	fun `test close fails on save failure and can be repeated`() {
		change(1, "a")
		storage.saveError = { RuntimeException("IO") }
		
		val error = assertFailsWith<IllegalStateException> { keeper.close() }
		assertTrue(error.message!!.contains("[1]"))
		assertTrue(errors.single().first.contains("save failed"))
		assertNotNull(keeper.touch(1))
		assertEquals(0, assistant.active)
		
		storage.saveError = null
		keeper.close()
		assertNull(keeper.touch(1))
		assertEquals(2, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get())
	}
	
	@Test
	fun `test close discards load in progress`() {
		val load = startBlockedLoad()
		val close = Async { keeper.close() }
		close.awaitKeeperWaiting()
		
		storage.loadBlock.countDown()
		assertEquals("Keeper is closed", load.failure().cause?.message)
		close.join()
		assertNull(keeper.touch(1))
		assertEquals(0, storage.saveCount.get())
		assertEquals(1, storage.freeCount.get(), "The discarded entity is freed")
		assertEquals(0, assistant.active)
		assertTrue(errors.isEmpty())
	}
	
	@Test
	fun `test close fails on load timeout`() {
		val load = startBlockedLoad()
		
		val error = assertFailsWith<IllegalStateException> { keeper.close() }
		assertTrue(error.message!!.contains("[1]"))
		assertTrue(errors.single().first.contains("waiting for load on close failed"))
		
		storage.loadBlock.countDown()
		assertEquals("Keeper is closed", load.failure().cause?.message)
		assertEquals(1, storage.freeCount.get())
		keeper.close()
	}
}
