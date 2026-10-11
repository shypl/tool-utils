package org.shypl.tool.utils.keeper

import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.AssistantTask
import org.shypl.tool.utils.assistant.TemporalAssistant
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TestKeeper {
	class TestEntity(val id: Int, var data: String = "init")

	/**
	 * Keeps all code in [tasks] until it is fired explicitly (never runs it inside the call).
	 */
	class ManualAssistant : TemporalAssistant {
		override val stopped = false
		val tasks: BlockingQueue<Task> = LinkedBlockingQueue()

		/**
		 * Refuse all code as a stopped assistant does.
		 */
		@Volatile var refuse = false

		class Task(val code: () -> Unit) : AssistantTask {
			override val scheduled = true
			@Volatile var cancelled = false
			override fun cancel() {
				cancelled = true
			}
		}

		val active: Int
			get() = tasks.count { !it.cancelled }

		override fun schedule(delay: Duration, code: () -> Unit): AssistantTask {
			if (refuse) return AssistantTask.DUMMY
			return Task(code).also { tasks.add(it) }
		}

		override fun repeat(delay: Duration, code: () -> Unit): AssistantTask = schedule(delay, code)

		override fun execute(code: () -> Unit): Boolean = schedule(Duration.ZERO, code).scheduled

		override fun charge(code: () -> Unit): AssistantTask = schedule(Duration.ZERO, code)

		fun fireExisting() {
			repeat(tasks.size) {
				val task = tasks.poll()
				if (task != null && !task.cancelled) task.code()
			}
		}
	}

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

	private lateinit var assistant: ManualAssistant
	private lateinit var storage: ControlledStorage
	private lateinit var keeper: StorageKeeper<Int, TestEntity>
	private val errors = ConcurrentLinkedQueue<Pair<String, Throwable?>>()
	private val errorHandler = ErrorHandler { message, error -> errors.add(message to error) }

	private fun createKeeper(storage: ControlledStorage, loadLimit: Duration = 500.milliseconds) = StorageKeeper<Int, TestEntity>(
		assistant = assistant,
		errorHandler = errorHandler,
		lifetime = 100.milliseconds,
		loadLimit = loadLimit,
		load = { storage.load(it) },
		save = { id, e -> storage.save(id, e) },
		free = { id, e -> storage.free(id, e) }
	)

	@BeforeTest
	fun setup() {
		assistant = ManualAssistant()
		storage = ControlledStorage()
		keeper = createKeeper(storage)
	}

	/**
	 * Starts the flush by the timer on another thread and waits until it blocks in the save.
	 */
	private fun startBlockedSave(): Async<Unit> {
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		val flush = Async { assistant.fireExisting() }
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS), "Save should start")
		return flush
	}

	/**
	 * Starts the flush by the timer on another thread and waits until it blocks in the free.
	 */
	private fun startBlockedFree(): Async<Unit> {
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)
		val flush = Async { assistant.fireExisting() }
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

	@Test
	fun `test resurrection from SAVING state`() {
		keeper.get(1)
		assertEquals(1, assistant.tasks.size, "Flush should be scheduled")

		val flush = startBlockedSave()

		// SAVING: the entity stays loaded
		assertNotNull(keeper.get(1))

		storage.saveBlock.countDown()
		flush.join()

		assertNotNull(keeper.touch(1), "Entity must be present after resurrection")
		assertEquals(0, storage.freeCount.get(), "Free must not be called as entity resurrected")
	}

	@Test
	fun `test load timeout`() {
		val load = startBlockedLoad()

		val error = assertFailsWith<IllegalStateException> { keeper.get(1) }
		assertTrue(error.message!!.contains("load timeout"))

		storage.loadBlock.countDown()
		load.join()
	}

	@Test
	fun `test touch during saving`() {
		keeper.get(1)
		val flush = startBlockedSave()

		assertNotNull(keeper.touch(1))

		storage.saveBlock.countDown()
		flush.join()

		// touch set restore: the entity stays READY with a new flush
		assertNotNull(keeper.touch(1))
		assertEquals(0, storage.freeCount.get())

		assistant.fireExisting()
		assertNull(keeper.touch(1))
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test touch behavior`() {
		keeper.get(1)
		val task1 = assistant.tasks.peek()
		assertNotNull(task1)

		keeper.touch(1)

		assertTrue(task1.cancelled, "Touch should cancel previous flush task")
		assertEquals(2, assistant.tasks.size, "Should have two tasks (one cancelled, one active)")
		assertEquals(1, assistant.active, "Only one active task")
	}

	@Test
	fun `test save failure retry`() {
		var fail = true
		storage.saveError = { if (fail) RuntimeException("IO").also { fail = false } else null }

		keeper.get(1)
		assistant.fireExisting()

		assertEquals(1, errors.size)
		assertTrue(errors.peek().first.contains("save failed"))
		assertNotNull(keeper.touch(1))
		assertEquals(1, assistant.active, "Should reschedule after fail")

		assistant.fireExisting()
		assertNull(keeper.touch(1), "Should be removed after successful save")
	}

	@Test
	fun `test full flush`() {
		keeper.get(1)
		keeper.get(2)

		assertTrue(keeper.flush())
		assertEquals(2, storage.saveCount.get())
		assertEquals(2, storage.freeCount.get())
		assertEquals(0, assistant.active, "Flush tasks should be canceled")
		assertTrue(keeper.flush())
	}

	@Test
	fun `test flush continues after save error`() {
		storage.saveError = { if (it == 1) RuntimeException("IO") else null }
		keeper.get(1)
		keeper.get(2)

		assertFalse(keeper.flush())
		assertEquals(2, storage.saveCount.get())
		assertEquals(1, errors.size)
		assertNotNull(keeper.touch(1))
		assertNull(keeper.touch(2))
	}

	@Test
	fun `test concurrent load`() {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)

		val loads = List(10) { Async { keeper.get(1) } }

		assertTrue(storage.onLoadStart.await(2, TimeUnit.SECONDS))
		storage.loadBlock.countDown()

		val entities = loads.map { it.join() }
		assertEquals(1, storage.loadCount.get(), "Only one load should be triggered")
		entities.forEach { assertSame(entities[0], it) }
		assertEquals(1, assistant.active)
	}

	@Test
	fun `test concurrent hold and release`() {
		val holders = List(100) {
			Async {
				keeper.hold(1)
				Thread.sleep(1)
				keeper.release(1)
			}
		}
		holders.forEach { it.join() }

		assertNotNull(keeper.touch(1))
		assertEquals(1, assistant.active)

		assistant.fireExisting()
		assertNull(keeper.touch(1), "Should be removed after flush")
		assertEquals(1, storage.saveCount.get())
	}

	@Test
	fun `test excess releases`() {
		keeper.hold(1)
		keeper.release(1)
		val error = assertFailsWith<IllegalStateException> { keeper.release(1) }
		assertTrue(error.message!!.contains("excess release"))
	}

	@Test
	fun `test free failure`() {
		val keeper = StorageKeeper<Int, TestEntity>(
			assistant, errorHandler, 100.milliseconds,
			load = { TestEntity(it) },
			save = { _, _ -> },
			free = { _, _ -> throw RuntimeException("Free error") }
		)

		keeper.get(1)
		assistant.fireExisting()

		assertEquals(1, errors.size)
		assertEquals("Free error", errors.peek().second!!.message)
		assertNull(keeper.touch(1), "Should still be removed even if free fails")
	}

	@Test
	fun `test hold during saving`() {
		keeper.get(1)
		val flush = startBlockedSave()

		keeper.hold(1)

		storage.saveBlock.countDown()
		flush.join()

		assertNotNull(keeper.touch(1))
		assertEquals(0, storage.freeCount.get())
		assertEquals(0, assistant.active, "Held entity should not be flushed")

		keeper.release(1)
		assistant.fireExisting()
		assertNull(keeper.touch(1))
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test release during saving keeps changes`() {
		val entity = keeper.get(1)
		val flush = startBlockedSave()

		keeper.hold(1)
		entity.data = "changed"
		keeper.release(1)

		storage.saveBlock.countDown()
		flush.join()

		assertNotNull(keeper.touch(1), "Entity changed during save must stay")
		assistant.fireExisting()
		assertEquals(2, storage.saveCount.get(), "Changes should be saved again")
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test held entity is not flushed by stale timer`() {
		keeper.get(1)
		val stale = assistant.tasks.peek()

		keeper.hold(1)
		assertTrue(stale.cancelled)
		stale.code() // the task started before it was canceled
		assertEquals(0, storage.saveCount.get(), "Held entity must not be saved by the timer")

		keeper.release(1)
		assistant.fireExisting()
		assertEquals(1, storage.saveCount.get())
		assertNull(keeper.touch(1))
	}

	@Test
	fun `test flush saves held entities and frees not held`() {
		keeper.get(1)
		keeper.hold(2)

		assertFalse(keeper.flush())
		assertEquals(2, storage.saveCount.get(), "Held entity should be saved too")
		assertEquals(1, storage.freeCount.get())
		assertNull(keeper.touch(1))
		assertNotNull(keeper.touch(2), "Held entity should stay loaded")
		assertEquals(0, assistant.active, "Held entity should not be flushed by the timer")

		keeper.release(2)
		assertTrue(keeper.flush())
		assertEquals(3, storage.saveCount.get())
		assertEquals(2, storage.freeCount.get())
	}

	@Test
	fun `test stale flush task ignores rescheduling`() {
		keeper.get(1)
		val stale = assistant.tasks.peek()

		keeper.get(1)
		stale.code() // the task started before it was canceled

		assertEquals(0, storage.saveCount.get())
		assertNotNull(keeper.touch(1))
	}

	@Test
	fun `test stale flush task ignores reloaded entry`() {
		keeper.get(1)
		val stale = assistant.tasks.peek()
		assistant.fireExisting()
		assertEquals(1, storage.freeCount.get())

		keeper.get(1)
		stale.code()

		assertEquals(1, storage.saveCount.get())
		assertNotNull(keeper.touch(1))
	}

	@Test
	fun `test wait timeout in freeing state`() {
		keeper.get(1)
		val flush = startBlockedFree()

		val error = assertFailsWith<IllegalStateException> { keeper.get(1) }
		assertTrue(error.message!!.contains("freeing timeout"))

		storage.freeBlock.countDown()
		flush.join()
	}

	@Test
	fun `test waiting thread interrupted`() {
		keeper.get(1)
		val flush = startBlockedFree()

		val waiter = Async {
			val error = runCatching { keeper.get(1) }.exceptionOrNull()
			error to Thread.interrupted()
		}
		waiter.awaitKeeperWaiting()
		waiter.thread.interrupt()
		val (error, interrupted) = waiter.join()

		assertIs<IllegalStateException>(error)
		assertTrue(error.message!!.contains("interrupted"))
		assertTrue(interrupted, "Thread should have interrupted flag set")

		storage.freeBlock.countDown()
		flush.join()
	}

	@Test
	fun `test freeing state successful wait`() {
		keeper.get(1)
		val flush = startBlockedFree()

		val reload = Async { keeper.get(1) }
		reload.awaitKeeperWaiting()

		storage.freeBlock.countDown()
		flush.join()
		reload.join()

		assertEquals(2, storage.loadCount.get())
	}

	@Test
	fun `test another thread load failure`() {
		storage.loadError = RuntimeException("Load fail")
		val load = startBlockedLoad()

		val waiter = Async { keeper.get(1) }
		waiter.awaitKeeperWaiting()

		storage.loadBlock.countDown()
		assertEquals("Load fail", load.failure().cause!!.message)

		val error = waiter.failure()
		assertTrue(error.message!!.contains("load failed"), "Unexpected error: ${error.message}")
		assertEquals("Load fail", error.cause!!.message, "Waiter should get the load error")
		assertEquals(1, storage.loadCount.get(), "Waiter should not repeat the failed load")
	}

	@Test
	fun `test hold waiting for load timeout does not pin entity`() {
		val load = startBlockedLoad()

		assertFailsWith<IllegalStateException> { keeper.hold(1) }

		storage.loadBlock.countDown()
		load.join()

		assistant.fireExisting()
		assertNull(keeper.touch(1), "Entity should be flushed")
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test hold waiting for load suspends flush`() {
		val load = startBlockedLoad()
		val holder = Async { keeper.hold(1) }
		holder.awaitKeeperWaiting()

		storage.loadBlock.countDown()
		assertSame(load.join(), holder.join())

		assertEquals(0, assistant.active, "Held entity should not be flushed")
		keeper.release(1)
		assertEquals(1, assistant.active)
	}

	@Test
	fun `test touch and get with holds`() {
		keeper.hold(1)

		assertNotNull(keeper.touch(1))
		assertEquals(0, assistant.active, "Flush should NOT be scheduled when held")

		assertNotNull(keeper.get(1))
		assertEquals(0, assistant.active)

		keeper.release(1)
		assertEquals(1, assistant.active)
	}

	@Test
	fun `test flush returns false`() {
		keeper.hold(1)
		assertFalse(keeper.flush())

		keeper.release(1)
		assertTrue(keeper.flush())
	}

	@Test
	fun `test load failure`() {
		storage.loadError = RuntimeException("Load error")

		val error = assertFailsWith<IllegalStateException> { keeper.get(1) }
		assertEquals("Load error", error.cause!!.message)
		assertNull(keeper.touch(1))

		storage.loadError = null
		assertNotNull(keeper.get(1), "Next access should load again")
		assertEquals(2, storage.loadCount.get())
	}

	@Test
	fun `test fatal load error is rethrown as is`() {
		val oom = OutOfMemoryError("test")
		storage.loadError = oom

		assertSame(oom, assertFailsWith<OutOfMemoryError> { keeper.get(1) })
		assertNull(keeper.touch(1))
	}

	@Test
	fun `test interrupted load restores interrupt flag`() {
		storage.loadError = InterruptedException()

		val (error, interrupted) = Async {
			runCatching { keeper.get(1) }.exceptionOrNull() to Thread.interrupted()
		}.join()

		assertIs<InterruptedException>(error!!.cause)
		assertTrue(interrupted)
	}

	@Test
	fun `test fatal save error keeps entry consistent`() {
		var fail = true
		storage.saveError = { if (fail) OutOfMemoryError("test").also { fail = false } else null }
		keeper.get(1)

		assertFailsWith<OutOfMemoryError> { assistant.fireExisting() }
		assertEquals(1, errors.size, "Fatal error should be reported")
		assertEquals(1, assistant.active, "Flush should be planned again")

		assistant.fireExisting()
		assertNull(keeper.touch(1))
		assertEquals(1, storage.freeCount.get())
	}

	@Test
	fun `test StorageKeeper constructors and delegation`() {
		val storage = object : Storage<Int, TestEntity> {
			override fun loadEntity(id: Int) = TestEntity(id)
			override fun saveEntity(id: Int, entity: TestEntity) {}
			override fun freeEntity(id: Int, entity: TestEntity) {}
		}

		val keeper1 = StorageKeeper(assistant, errorHandler, 1.seconds, storage, 1.seconds)
		assertNotNull(keeper1.get(1))

		var saved = false
		val keeper2 = StorageKeeper<Int, TestEntity>(
			assistant, errorHandler, 1.seconds,
			load = { TestEntity(it) },
			save = { _, _ -> saved = true },
			free = { _, _ -> }
		)
		keeper2.get(2)
		keeper2.flush()
		assertTrue(saved)
	}

	@Test
	fun `test invalid durations`() {
		assertFailsWith<IllegalArgumentException> {
			StorageKeeper<Int, TestEntity>(assistant, errorHandler, (-1).seconds, { TestEntity(it) }, { _, _ -> }, { _, _ -> })
		}
		assertFailsWith<IllegalArgumentException> {
			StorageKeeper<Int, TestEntity>(assistant, errorHandler, 1.seconds, { TestEntity(it) }, { _, _ -> }, { _, _ -> }, (-1).seconds)
		}
	}

	@Test
	fun `test get without hold`() {
		assertNotNull(keeper.get(1))
		assertEquals(1, assistant.active)
	}

	@Test
	fun `test refused flush is reported`() {
		assistant.refuse = true

		assertNotNull(keeper.get(1))
		assertEquals(1, errors.size)
		assertTrue(errors.peek().first.contains("flush is not planned"))

		assistant.refuse = false
		keeper.get(1)
		assertEquals(1, assistant.active, "Next access should plan the flush")
	}

	@Test
	fun `test release non-existent entry`() {
		val error = assertFailsWith<IllegalStateException> { keeper.release(999) }
		assertTrue(error.message!!.contains("does not exist"))
	}

	@Test
	fun `test touch non-existent entry`() {
		assertNull(keeper.touch(999))
		assertNull(keeper.touchHold(999))
	}

	@Test
	fun `test touch during loading`() {
		val load = startBlockedLoad()

		assertNull(keeper.touch(1), "touch should return null during LOADING")
		assertNull(keeper.touchHold(1), "touchHold should return null during LOADING")

		storage.loadBlock.countDown()
		load.join()

		assertNotNull(keeper.touch(1), "touch should return entity after LOADING is finished")
	}

	@Test
	fun `test touch during freeing`() {
		keeper.get(1)
		val flush = startBlockedFree()

		assertNull(keeper.touch(1), "touch should return null during FREEING")
		assertNull(keeper.touchHold(1), "touchHold should return null during FREEING")

		storage.freeBlock.countDown()
		flush.join()
	}

	@Test
	fun `test touchCapture`() {
		var called = 0
		keeper.touchCapture(1) { called++ }
		assertEquals(0, called)
		assertEquals(0, storage.loadCount.get(), "touchCapture must not load")

		keeper.get(1)
		keeper.touchCapture(1) {
			called++
			assertEquals(0, assistant.active, "Entity should be held")
		}
		assertEquals(1, called)
		assertEquals(1, assistant.active, "Entity should be released")
	}

	@Test
	fun `test capture keeps block error`() {
		val error = assertFailsWith<IllegalArgumentException> {
			keeper.capture(1) {
				keeper.release(1)
				throw IllegalArgumentException("block")
			}
		}
		assertEquals("block", error.message)
		assertIs<IllegalStateException>(error.suppressed.single(), "Release error should be suppressed")
	}

	@Test
	fun `test save`() {
		storage.saveError = { if (it == 1) RuntimeException("IO") else null }
		keeper.get(1)
		keeper.hold(2)
		keeper.get(3)

		keeper.save()

		assertEquals(3, storage.saveCount.get(), "Held entities are saved too, errors don't stop saving")
		assertEquals(1, errors.size)
		assertEquals(0, storage.freeCount.get())
		assertEquals(3, listOf(1, 2, 3).count { keeper.touch(it) != null })

		keeper.release(2)
		assertTrue(keeper.flush().not(), "Entity 1 still fails to save")
	}

	@Test
	fun `test save skips entries being loaded or saved`() {
		val load = startBlockedLoad()
		keeper.save()
		val visited = mutableListOf<Int>()
		keeper.forEach { id, _ -> visited.add(id) }
		assertEquals(emptyList(), visited)
		storage.loadBlock.countDown()
		load.join()

		val flush = startBlockedSave()
		keeper.save()
		assertEquals(1, storage.saveCount.get(), "Entity being saved should not be saved concurrently")
		storage.saveBlock.countDown()
		flush.join()
	}

	@Test
	fun `test save skips entries being freed`() {
		keeper.get(1)
		val flush = startBlockedFree()

		keeper.save()
		val visited = mutableListOf<Int>()
		keeper.forEachEntity { visited.add(it.id) }

		assertEquals(1, storage.saveCount.get())
		assertEquals(emptyList(), visited)

		storage.freeBlock.countDown()
		flush.join()
	}

	@Test
	fun `test recursive access from load fails fast`() {
		lateinit var keeper: StorageKeeper<Int, TestEntity>
		keeper = StorageKeeper(
			assistant, errorHandler, 1.seconds,
			load = { keeper.get(it) },
			save = { _, _ -> },
			free = { _, _ -> },
			loadLimit = 10.seconds,
		)

		val error = assertFailsWith<IllegalStateException> { keeper.get(1) }
		assertTrue(error.cause!!.message!!.contains("recursive access during loading"), "Unexpected error: ${error.cause}")
	}

	@Test
	fun `test recursive access from free fails fast`() {
		lateinit var keeper: StorageKeeper<Int, TestEntity>
		keeper = StorageKeeper(
			assistant, errorHandler, 1.seconds,
			load = { TestEntity(it) },
			save = { _, _ -> },
			free = { id, _ -> keeper.get(id) },
			loadLimit = 10.seconds,
		)

		keeper.get(1)
		assertTrue(keeper.flush())

		assertEquals(1, errors.size)
		assertTrue(errors.peek().first.contains("free failed"))
		assertTrue(errors.peek().second!!.message!!.contains("recursive access during freeing"))
	}
}
