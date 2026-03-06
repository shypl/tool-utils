@file:Suppress("unused")

package org.shypl.tool.utils.keeper

import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertTrue
import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.ErrorHandler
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class KeeperConcurrencyTest {
	class TestEntity(val id: Int, var data: String = "init")
	
	class ManualAssistant : TemporalAssistant {
		val tasks: BlockingQueue<Task> = LinkedBlockingQueue()
		
		class Task(val code: () -> Unit) : Cancelable {
			@Volatile var cancelled = false
			override fun cancel() {
				cancelled = true
			}
		}
		
		override fun schedule(delay: Duration, code: () -> Unit): Cancelable {
			val task = Task(code)
			tasks.add(task)
			return task
		}
		
		override fun repeat(delay: Duration, code: () -> Unit): Cancelable = Cancelable.DUMMY
		override fun execute(code: () -> Unit) {
			code()
		}
		
		override fun charge(code: () -> Unit): Cancelable {
			code(); return Cancelable.DUMMY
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
		@Volatile var loadBlock = CountDownLatch(0)
		@Volatile var saveBlock = CountDownLatch(0)
		
		fun load(id: Int): TestEntity {
			loadCount.incrementAndGet()
			onLoadStart.countDown()
			loadBlock.await()
			return TestEntity(id)
		}
		
		fun save(id: Int, entity: TestEntity) {
			saveCount.incrementAndGet()
			onSaveStart.countDown()
			saveBlock.await()
		}
		
		fun free(id: Int, entity: TestEntity) {
			freeCount.incrementAndGet()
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
	fun `test touch behavior`() {
		keeper.get(1)
		val task1 = assistant.tasks.peek()
		assertNotNull(task1)
		
		keeper.touch(1)
		
		assertTrue(task1!!.cancelled, "Touch should cancel previous flush task")
		assertEquals(2, assistant.tasks.size, "Should have two tasks (one cancelled, one active)")
		assertEquals(1, assistant.tasks.count { !it.cancelled }, "Only one active task")
	}
	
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
					fail = false;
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
}


