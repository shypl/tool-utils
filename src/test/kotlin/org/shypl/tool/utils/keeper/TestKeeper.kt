@file:Suppress("unused")

package org.shypl.tool.utils.keeper

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertTrue
import org.shypl.tool.utils.ErrorHandler
import org.shypl.tool.utils.assistant.TemporalAssistant
import org.shypl.tool.utils.assistant.AssistantTask
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TestKeeper {
	class TestEntity(val id: Int, var data: String = "init")
	
	class ManualAssistant : TemporalAssistant {
		override val stopped = false
		val tasks: BlockingQueue<Task> = LinkedBlockingQueue()
		
		class Task(val code: () -> Unit) : AssistantTask {
			override val scheduled = true
			@Volatile var cancelled = false
			override fun cancel() {
				cancelled = true
			}
		}
		
		override fun schedule(delay: Duration, code: () -> Unit): AssistantTask {
			val task = Task(code)
			tasks.add(task)
			return task
		}
		
		override fun repeat(delay: Duration, code: () -> Unit): AssistantTask = AssistantTask.DUMMY
		override fun execute(code: () -> Unit): Boolean {
			code()
			return true
		}
		
		override fun charge(code: () -> Unit): AssistantTask {
			code(); return AssistantTask.DUMMY
		}
		
		fun fireExisting() {
			val count = tasks.size
			repeat(count) {
				val task = tasks.poll()
				if (task != null && !task.cancelled) task.code()
			}
		}
	}
	
	private lateinit var assistant: ManualAssistant
	private lateinit var storage: ControlledStorage
	private lateinit var keeper: StorageKeeper<Int, TestEntity, TestEntity, TestEntity>
	private val errors = ConcurrentLinkedQueue<Throwable>()
	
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
		@Volatile var failLoad = false
		
		fun load(id: Int): TestEntity {
			loadCount.incrementAndGet()
			onLoadStart.countDown()
			loadBlock.await()
			if (failLoad) throw RuntimeException("Load fail")
			return TestEntity(id)
		}
		
		fun save(id: Int, entity: TestEntity) {
			saveCount.incrementAndGet()
			onSaveStart.countDown()
			saveBlock.await()
		}
		
		fun free(id: Int, entity: TestEntity) {
			freeCount.incrementAndGet()
			onFreeStart.countDown()
			freeBlock.await()
		}
	}
	
	@BeforeTest
	fun setup() {
		assistant = ManualAssistant()
		storage = ControlledStorage()
		val errorHandler = object : ErrorHandler {
			override fun handleError(message: String, error: Throwable?) {
				if (error != null) errors.add(error)
			}
		}
		keeper = StorageKeeper(
			assistant = assistant,
			lifetime = 100.milliseconds,
			loadLimit = 500.milliseconds,
			errorHandler = errorHandler,
			load = { storage.load(it) },
			save = { id, e -> storage.save(id, e) },
			dispose = { id, e -> storage.free(id, e) }
		)
	}
	
	@Test
	fun `test resurrection from SAVING state`() {
		// 1. Объект загружен, flush запланирован в assistant.tasks
		keeper.get(1)
		assertEquals(1, assistant.tasks.size, "Flush should be scheduled")
		
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		
		// 2. Запускаем выполнение задач ассистента в отдельном потоке
		val flushThread = Thread {
			assistant.fireExisting()
		}
		flushThread.start()
		
		// Ждем, пока поток дойдет до выполнения save()
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS), "Save should start in background thread")
		
		// 3. Состояние сейчас SAVING. Пытаемся получить объект.
		// Он должен перевестись в READY и не удалиться.
		val entity = keeper.get(1)
		assertNotNull(entity)
		
		storage.saveBlock.countDown() // Разблокируем save()
		flushThread.join()
		
		// Проверяем, что сущность осталась в кэше
		assertNotNull(keeper.touch(1), "Entity must be present after resurrection")
		assertEquals(0, storage.freeCount.get(), "Free must not be called as entity resurrected")
	}
	
	@Test
	fun `test load timeout`() {
		storage.loadBlock = CountDownLatch(1)
		storage.onLoadStart = CountDownLatch(1)
		
		val t1 = Thread { keeper.get(1) }
		t1.start()
		
		assertTrue(storage.onLoadStart.await(2, TimeUnit.SECONDS), "Load should start")
		
		val error = assertFailsWith<RuntimeException> {
			keeper.get(1)
		}
		
		assertTrue(error.message!!.contains("timeout"))
		
		storage.loadBlock.countDown()
		t1.join()
	}
	
	@Test
	fun `test touch during saving`() {
		keeper.get(1)
		
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		
		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()
		
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))
		
		// Состояние SAVING. Делаем touch.
		val entity = keeper.touch(1)
		assertNotNull(entity)
		
		storage.saveBlock.countDown()
		flushThread.join()
		
		// Объект должен остаться в READY (т.к. touch выставил restore)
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
		
		assertTrue(task1!!.cancelled, "Touch should cancel previous flush task")
		assertEquals(2, assistant.tasks.size, "Should have two tasks (one cancelled, one active)")
		assertEquals(1, assistant.tasks.count { !it.cancelled }, "Only one active task")
	}
	
	@Suppress("AssignedValueIsNeverRead")
	@Test
	fun `test save failure retry`() {
		var fail = true
		val failingKeeper = StorageKeeper(
			assistant = assistant,
			lifetime = 100.milliseconds,
			errorHandler = object : ErrorHandler {
				override fun handleError(message: String, error: Throwable?) {
					errors.add(error!!)
				}
			},
			load = { it: Int -> TestEntity(it) },
			save = { _, _ ->
				if (fail) {
					fail = false
					throw RuntimeException("IO")
				}
			},
			dispose = { _, _ -> }
		)
		
		failingKeeper.get(1)
		assistant.fireExisting() // Первая попытка - провал
		
		assertEquals(1, errors.size)
		assertNotNull(failingKeeper.touch(1))
		assertEquals(1, assistant.tasks.count { !it.cancelled }, "Should reschedule after fail")
		
		assistant.fireExisting() // Вторая попытка - успех
		assertNull(failingKeeper.touch(1), "Should be removed after successful save")
	}
	
	@Test
	fun `test full flush`() {
		keeper.get(1)
		keeper.get(2)
		
		val result = keeper.flush()
		assertTrue(result)
		assertEquals(2, storage.saveCount.get())
		assertEquals(2, storage.freeCount.get())
		assertTrue(keeper.flush())
	}
	
	@Test
	fun `test concurrent load`() {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)
		
		val threads = List(10) {
			Thread { keeper.get(1) }.apply { start() }
		}
		
		assertTrue(storage.onLoadStart.await(2, TimeUnit.SECONDS))
		assertEquals(1, storage.loadCount.get(), "Only one load should be triggered")
		
		storage.loadBlock.countDown()
		threads.forEach { it.join(5000) }
		
		assertEquals(1, storage.loadCount.get())
	}
	
	@Test
	fun `test concurrent hold and release`() {
		val count = 100
		val threads = List(count) {
			Thread {
				keeper.hold(1)
				Thread.sleep(1)
				keeper.release(1)
			}
		}
		
		threads.forEach { it.start() }
		threads.forEach { it.join() }
		
		// После всех hold/release объект должен быть в кэше и запланирован на flush
		assertNotNull(keeper.touch(1))
		assertEquals(1, assistant.tasks.count { !it.cancelled })
		
		assistant.fireExisting()
		assertNull(keeper.touch(1), "Should be removed after flush")
		assertEquals(1, storage.saveCount.get())
	}
	
	@Test
	fun `test excess releases`() {
		keeper.hold(1)
		keeper.release(1)
		assertFailsWith<RuntimeException> {
			keeper.release(1)
		}
	}
	
	@Test
	fun `test free failure`() {
		val keeperWithFailingFree = StorageKeeper<Int, TestEntity, TestEntity, TestEntity>(
			assistant = assistant,
			lifetime = 100.milliseconds,
			errorHandler = object : ErrorHandler {
				override fun handleError(message: String, error: Throwable?) {
					errors.add(error!!)
				}
			},
			load = { id: Int -> TestEntity(id) },
			save = { _, _ -> },
			dispose = { _, _ -> throw RuntimeException("Free error") }
		)
		
		keeperWithFailingFree.get(1)
		assistant.fireExisting()
		
		assertEquals(1, errors.size)
		assertTrue(errors.peek()!!.message!!.contains("Free error"))
		assertNull(keeperWithFailingFree.touch(1), "Should still be removed even if free fails")
	}
	
	@Test
	fun `test hold during saving`() {
		keeper.get(1)
		
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		
		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()
		
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))
		
		// Состояние SAVING. Делаем hold.
		keeper.hold(1)
		
		storage.saveBlock.countDown()
		flushThread.join()
		
		// Объект должен остаться в READY (т.к. был hold) и не удалиться
		val entry = keeper.touch(1)
		assertNotNull(entry)
		assertEquals(0, storage.freeCount.get())
		
		keeper.release(1)
		assistant.fireExisting()
		assertNull(keeper.touch(1))
		assertEquals(1, storage.freeCount.get())
	}
	
	@Test
	fun `test wait timeout in freeing state`() {
		keeper.get(1)
		
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)
		
		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()
		
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))
		storage.saveBlock.countDown()
		
		assertTrue(storage.onFreeStart.await(2, TimeUnit.SECONDS))
		// Теперь состояние FREEING и поток заблокирован в free()
		
		val error = assertFailsWith<RuntimeException> {
			keeper.get(1)
		}
		assertTrue(error.message!!.contains("freeing timeout"))
		
		storage.freeBlock.countDown()
		flushThread.join()
	}
	
	@Test
	fun `test waiting thread interrupted`() {
		keeper.get(1)
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)
		
		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()
		
		assertTrue(storage.onSaveStart.await(2, TimeUnit.SECONDS))
		storage.saveBlock.countDown()
		assertTrue(storage.onFreeStart.await(2, TimeUnit.SECONDS))
		
		var interrupted = false
		val waiterThread = Thread {
			try {
				keeper.get(1)
			}
			catch (e: RuntimeException) {
				errors.add(e)
				interrupted = Thread.interrupted()
			}
		}
		waiterThread.start()
		Thread.sleep(100)
		waiterThread.interrupt()
		waiterThread.join()
		
		val error = errors.last()
		assertTrue(error.message!!.contains("interrupted"))
		assertTrue(interrupted, "Thread should have interrupted flag set")
		
		storage.freeBlock.countDown()
		flushThread.join()
	}

	@Test
	fun `test freeing state successful wait`() {
		keeper.get(1)
		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)
		
		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()
		
		storage.onSaveStart.await()
		storage.saveBlock.countDown()
		storage.onFreeStart.await()
		
		val reloadThread = Thread {
			keeper.get(1)
		}
		reloadThread.start()
		
		Thread.sleep(100)
		storage.freeBlock.countDown()
		flushThread.join()
		reloadThread.join()
		
		assertEquals(2, storage.loadCount.get())
	}

	@Test
	fun `test another thread load failure`() {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)
		storage.failLoad = true
		
		val t1 = Thread {
			try { keeper.get(1) } catch (e: Exception) {}
		}
		t1.start()
		
		storage.onLoadStart.await()
		
		val t2 = Thread {
			try { keeper.get(1) } catch (e: Exception) { errors.add(e) }
		}
		t2.start()
		
		Thread.sleep(100)
		
		storage.loadBlock.countDown()
		t1.join()
		t2.join()
		
		val error = errors.last()
		assertTrue(error.message!!.contains("is not exist"), "Expected 'is not exist' error but got: ${error.message}")
	}

	@Test
	fun `test touch and get with holds`() {
		keeper.hold(1)
		
		// touch while holds > 0 (tryScheduleFlush should skip)
		val e1 = keeper.touch(1)
		assertNotNull(e1)
		assertEquals(0, assistant.tasks.count { !it.cancelled }, "Flush should NOT be scheduled when held")
		
		// get while holds > 0
		val e2 = keeper.get(1)
		assertNotNull(e2)
		assertEquals(0, assistant.tasks.count { !it.cancelled })
		
		keeper.release(1)
		assertEquals(1, assistant.tasks.count { !it.cancelled })
	}

	@Test
	fun `test flush returns false`() {
		keeper.hold(1)
		val result = keeper.flush()
		kotlin.test.assertFalse(result)
		
		keeper.release(1)
		assertTrue(keeper.flush())
	}

	@Test
	fun `test doFlush with null entry`() {
		// This is hard to trigger naturally, but we can call it if we know the ID
		// and ensure it's removed just before doFlush's computeIfPresent.
		// Since we can't easily hook into computeIfPresent, we'll just call it for a non-existent ID.
		// doFlush(id) calls entities.computeIfPresent(id). If id is not in map, it returns null.
		
		// AbstractKeeper.doFlush is private, but we can call it via reflection if we REALLY want 100% coverage
		val doFlushMethod = AbstractKeeper::class.java.getDeclaredMethod("doFlush", Any::class.java)
		doFlushMethod.isAccessible = true
		doFlushMethod.invoke(keeper, 999) // Should just return safely (line 211)
	}
	
	@Test
	fun `test load failure`() {
		val failingKeeper = StorageKeeper<Int, TestEntity, TestEntity, TestEntity>(
			assistant = assistant,
			lifetime = 100.milliseconds,
			errorHandler = object : ErrorHandler {
				override fun handleError(message: String, error: Throwable?) {}
			},
			load = { throw RuntimeException("Load error") },
			save = { _, _ -> },
			dispose = { _, _ -> }
		)
		
		assertFailsWith<RuntimeException> { failingKeeper.get(1) }
		assertNull(failingKeeper.touch(1))
	}
	
	@Test
	fun `test StorageKeeper constructors and delegation`() {
		val storage = object : Storage<Int, TestEntity> {
			override fun loadEntity(id: Int) = TestEntity(id)
			override fun saveEntity(id: Int, entity: TestEntity) {}
			override fun freeEntity(id: Int, entity: TestEntity) {}
		}
		
		val keeper1 = StorageKeeper(assistant, 1.seconds, 1.seconds, object : ErrorHandler {
			override fun handleError(message: String, error: Throwable?) {}
		}, storage)
		
		assertNotNull(keeper1.get(1))
		
		var saved = false
		val keeper2 = StorageKeeper<Int, TestEntity, TestEntity, TestEntity>(
			assistant, 1.seconds, 1.seconds,
			object : ErrorHandler {
				override fun handleError(message: String, error: Throwable?) {}
			},
			load = { TestEntity(it) },
			save = { _, _ -> saved = true },
			dispose = { _, _ -> }
		)
		
		keeper2.get(2)
		keeper2.flush()
		assertTrue(saved)
		
		// Test handleError delegation
		val errors = mutableListOf<String>()
		val errorHandler = object : ErrorHandler {
			override fun handleError(message: String, error: Throwable?) {
				errors.add(message)
			}
		}
		val keeper3 = StorageKeeper<Int, TestEntity, TestEntity, TestEntity>(
			assistant, 1.seconds, 1.seconds,
			errorHandler,
			load = { TestEntity(it) },
			save = { _, _ -> throw RuntimeException("save fail") },
			dispose = { _, _ -> }
		)
		keeper3.get(3)
		keeper3.flush()
		assertEquals(1, errors.size)
		assertTrue(errors[0].contains("save failed"))
	}
	
	@Test
	fun `test get without hold`() {
		val e = keeper.get(1)
		assertNotNull(e)
		// Should be scheduled for flush immediately
		assertEquals(1, assistant.tasks.count { !it.cancelled })
	}
	
	@Test
	fun `test entry not exist after compute`() {
		val keeperWithMockMap = object : AbstractKeeper<Int, TestEntity, TestEntity, TestEntity>(assistant, 1.seconds) {
			override fun load(id: Int) = TestEntity(id)
			override fun save(id: Int, entity: TestEntity) {}
			override fun free(id: Int, entity: TestEntity) {}
			override fun handleError(message: String, error: Throwable?) {}
		}
		
		val field = AbstractKeeper::class.java.getDeclaredField("entities").apply { isAccessible = true }
		@Suppress("UNCHECKED_CAST")
		field.get(keeperWithMockMap) as ConcurrentHashMap<Int, Any>
		
		val mockMap = object : ConcurrentHashMap<Int, Any>() {
			override fun compute(key: Int, remappingFunction: java.util.function.BiFunction<in Int, in Any?, out Any?>): Any? {
				return null
			}
		}
		field.set(keeperWithMockMap, mockMap)
		
		val error = assertFailsWith<RuntimeException> {
			keeperWithMockMap.get(1)
		}
		assertTrue(error.message!!.contains("compute failed"))
	}
	
	@Test
	fun `test entry state change to ABSENT after load failure`() {
		val keeperWithAccess = object : AbstractKeeper<Int, TestEntity, TestEntity, TestEntity>(assistant, 1.seconds) {
			val entitiesField = AbstractKeeper::class.java.getDeclaredField("entities").apply { isAccessible = true }
			@Suppress("UNCHECKED_CAST")
			val entitiesMap = entitiesField.get(this) as MutableMap<Int, Any>
			
			override fun load(id: Int): TestEntity {
				throw RuntimeException("Load fail")
			}
			override fun save(id: Int, entity: TestEntity) {}
			override fun free(id: Int, entity: TestEntity) {}
			override fun handleError(message: String, error: Throwable?) {}
		}
		
		assertFailsWith<RuntimeException> {
			keeperWithAccess.get(1)
		}
		
		// Map should be empty
		assertTrue(keeperWithAccess.entitiesMap.isEmpty())
	}
	
	@Test
	fun `test release non-existent entry`() {
		assertFailsWith<RuntimeException> {
			keeper.release(999)
		}
	}
	
	@Test
	fun `test touch non-existent entry`() {
		assertNull(keeper.touch(999))
	}

	@Test
	fun `test freeing state after awaitLatch`() {
		// Специальный ассистент, который немедленно выполняет запланированные задачи.
		// Это позволит doFlush завершиться до того, как t2 проснется.
		val immediateAssistant = object : TemporalAssistant {
			override val stopped = false
			override fun schedule(delay: Duration, code: () -> Unit): AssistantTask {
				code()
				return AssistantTask.DUMMY
			}
			override fun repeat(delay: Duration, code: () -> Unit): AssistantTask = AssistantTask.DUMMY
			override fun execute(code: () -> Unit): Boolean {
				code()
				return true
			}
			override fun charge(code: () -> Unit): AssistantTask { code(); return AssistantTask.DUMMY }
		}

		val storage = ControlledStorage()
		val keeper = StorageKeeper<Int, TestEntity, TestEntity, TestEntity>(
			assistant = immediateAssistant,
			lifetime = 0.milliseconds,
			loadLimit = 1.seconds,
			errorHandler = object : ErrorHandler { override fun handleError(message: String, error: Throwable?) {} },
			load = { storage.load(it) },
			save = { _, _ -> },
			dispose = { _, _ -> }
		)

		storage.loadBlock = CountDownLatch(1)
		storage.onLoadStart = CountDownLatch(1)

		val t1 = Thread { keeper.get(1) }
		t1.start()
		storage.onLoadStart.await()

		val t2 = Thread { keeper.get(1) }
		t2.start()

		// Даем t2 зайти в awaitLatch
		Thread.sleep(100)

		storage.loadBlock.countDown()
		// t1 продолжает. Внутри doGet он:
		// 1. Ставит READY
		// 2. Вызывает scheduleFlush
		// 3. Наш immediateAssistant сразу запускает doFlush
		// 4. doFlush переводит READY -> SAVING -> FREEING -> удаляет из карты
		// 5. doFlush завершается
		// 6. t1 выходит из synchronized и попадает в finally { loadLatch.countDown() }

		t1.join()
		t2.join()

		// Если t2 сделал continue и пошел на второй круг, loadCount должен быть 2
		assertEquals(2, storage.loadCount.get(), "Should have reloaded after seeing FREEING state")
	}

	@Test
	fun `test touch during loading`() {
		storage.onLoadStart = CountDownLatch(1)
		storage.loadBlock = CountDownLatch(1)

		val t1 = Thread { keeper.get(1) }
		t1.start()

		storage.onLoadStart.await()

		// State is LOADING
		assertNull(keeper.touch(1), "touch should return null during LOADING")

		storage.loadBlock.countDown()
		t1.join()

		assertNotNull(keeper.touch(1), "touch should return entity after LOADING is finished")
	}

	@Test
	fun `test touch during freeing`() {
		keeper.get(1)

		storage.onSaveStart = CountDownLatch(1)
		storage.saveBlock = CountDownLatch(1)
		storage.onFreeStart = CountDownLatch(1)
		storage.freeBlock = CountDownLatch(1)

		val flushThread = Thread { assistant.fireExisting() }
		flushThread.start()

		storage.onSaveStart.await()
		storage.saveBlock.countDown()

		storage.onFreeStart.await()
		// State is FREEING

		assertNull(keeper.touch(1), "touch should return null during FREEING")

		storage.freeBlock.countDown()
		flushThread.join()
	}
}


