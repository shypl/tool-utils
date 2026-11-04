package org.shypl.tool.utils.operation

import org.shypl.tool.utils.Cancelable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestOperation {
	@Test
	fun testActionInvokeAndCancel() {
		val calls = mutableListOf<String>()
		val action = object : OperationAction1<String>({ calls += it }) {
			override fun onCancel() {
				calls += "cancel"
			}
		}
		action("a")
		action("b")
		action.invokeAndCancel("c")
		action("d")
		action.invokeAndCancel("e")
		action.cancel()
		assertEquals(listOf("a", "b", "c", "cancel"), calls)
	}

	@Test
	fun testActionArities() {
		val calls = mutableListOf<String>()
		val a0 = OperationAction0 { calls += "0" }
		val a2 = OperationAction2<Int, String> { a, b -> calls += "$a$b" }
		val a3 = OperationAction3<Int, String, Char> { a, b, c -> calls += "$a$b$c" }
		val a4 = OperationAction4<Int, String, Char, Long> { a, b, c, d -> calls += "$a$b$c$d" }
		a0()
		a2(1, "x")
		a3(2, "y", 'z')
		a4(3, "y", 'z', 7L)
		a0.invokeAndCancel()
		a2.invokeAndCancel(3, "x")
		a3.invokeAndCancel(4, "y", 'z')
		a4.invokeAndCancel(5, "y", 'z', 7L)
		a0()
		a2(5, "x")
		a3(6, "y", 'z')
		a4(7, "y", 'z', 7L)
		assertEquals(listOf("0", "1x", "2yz", "3yz7", "0", "3x", "4yz", "5yz7"), calls)
	}

	@Test
	fun testActionCancel() {
		var canceled = 0
		var called = 0
		val action = object : OperationAction0({ ++called }) {
			override fun onCancel() {
				++canceled
			}
		}
		action.cancel()
		action.cancel()
		action()
		action.invokeAndCancel()
		assertEquals(0, called)
		assertEquals(1, canceled)
	}

	@Test
	fun testActionErrorCancels() {
		var canceled = 0
		val action = object : OperationAction0({ error("a") }) {
			override fun onCancel() {
				++canceled
			}
		}
		assertEquals("a", assertFailsWith<IllegalStateException> { action() }.message)
		assertEquals(1, canceled)
		action()
		assertEquals(1, canceled)
	}

	@Test
	fun testActionCaughtErrorCancels() {
		val caught = mutableListOf<String>()
		var canceled = 0
		val action = object : OperationAction0({ error("a") }) {
			override fun catchError(error: Throwable) {
				caught += error.message!!
			}

			override fun onCancel() {
				++canceled
			}
		}
		action()
		action()
		assertEquals(listOf("a"), caught)
		assertEquals(1, canceled)

		val once = object : OperationAction0({ error("b") }) {
			override fun catchError(error: Throwable) {
				caught += error.message!!
			}

			override fun onCancel() {
				++canceled
			}
		}
		once.invokeAndCancel()
		assertEquals(listOf("a", "b"), caught)
		assertEquals(2, canceled)
	}

	@Test
	fun testActionCancelErrorSuppressed() {
		val action = object : OperationAction0({ error("a") }) {
			override fun onCancel() {
				error("cancel")
			}
		}
		val error = assertFailsWith<IllegalStateException> { action.invokeAndCancel() }
		assertEquals("a", error.message)
		assertEquals(listOf("cancel"), error.suppressed.map { it.message })
	}

	@Test
	fun testDepoInvokeReachesEveryObserver() {
		val depo = OperationDepo0()
		val calls = mutableListOf<String>()
		depo.add {
			calls += "a"
			error("a")
		}
		depo.add { calls += "b" }
		depo.add {
			calls += "c"
			error("c")
		}
		val error = assertFailsWith<IllegalStateException> { depo() }
		assertEquals(listOf("a", "b", "c"), calls)
		assertEquals("a", error.message)
		assertEquals(listOf("c"), error.suppressed.map { it.message })
		assertEquals(3, depo.size)
	}

	@Test
	fun testDepoInvokeSkipsRemovedAndIgnoresAdded() {
		val depo = OperationDepo0()
		val calls = mutableListOf<String>()
		var b = Cancelable.DUMMY
		depo.add {
			calls += "a"
			b.cancel()
			depo.add { calls += "added" }
		}
		b = depo.add { calls += "b" }
		depo()
		assertEquals(listOf("a"), calls)
		assertEquals(2, depo.size)
	}

	@Test
	fun testDepoReentrantInvokeAndCancelInvokesEachObserverOnce() {
		val depo = OperationDepo0()
		val calls = mutableListOf<String>()
		depo.add { calls += "a" }
		depo.add {
			calls += "b"
			depo.invokeAndCancel()
		}
		depo.add { calls += "c" }
		depo.invokeAndCancel()
		assertEquals(listOf("a", "b", "c"), calls)
		assertEquals(0, depo.size)
	}

	@Test
	fun testDepoInvokeAndCancelSkipsCanceledAndDropsAdded() {
		val depo = OperationDepo0()
		val calls = mutableListOf<String>()
		var b = Cancelable.DUMMY
		depo.add {
			calls += "a"
			b.cancel()
			depo.add { calls += "added" }
		}
		b = depo.add { calls += "b" }
		depo.invokeAndCancel()
		assertEquals(listOf("a"), calls)
		assertEquals(0, depo.size)
	}

	@Test
	fun testDepoInvokeAndCancelCancelsAfterErrors() {
		val depo = OperationDepo0()
		val calls = mutableListOf<String>()
		depo.add { error("a") }
		depo.add { calls += "b" }
		assertEquals("a", assertFailsWith<IllegalStateException> { depo.invokeAndCancel() }.message)
		assertEquals(listOf("b"), calls)
		assertEquals(0, depo.size)
	}

	@Test
	fun testDepoArities() {
		val calls = mutableListOf<String>()
		val d1 = OperationDepo1<Int>()
		val d2 = OperationDepo2<Int, String>()
		val d3 = OperationDepo3<Int, String, Char>()
		val d4 = OperationDepo4<Int, String, Char, Long>()
		d1.add { calls += "$it" }
		d2.add { a, b -> calls += "$a$b" }
		d3.add { a, b, c -> calls += "$a$b$c" }
		d4.add { a, b, c, d -> calls += "$a$b$c$d" }
		d1(1)
		d2(2, "x")
		d3(3, "y", 'z')
		d4(3, "y", 'z', 7L)
		d1.invokeAndCancel(4)
		d2.invokeAndCancel(5, "x")
		d3.invokeAndCancel(6, "y", 'z')
		d4.invokeAndCancel(6, "y", 'z', 7L)
		d1(7)
		d2(8, "x")
		d3(9, "y", 'z')
		d4(9, "y", 'z', 7L)
		assertEquals(listOf("1", "2x", "3yz", "3yz7", "4", "5x", "6yz", "6yz7"), calls)
	}

	@Test
	fun testDepoDuplicatesAndRemove() {
		val depo = OperationDepo1<Int>()
		val calls = mutableListOf<Int>()
		val observer: (Int) -> Unit = { calls += it }
		val first = depo.add(observer)
		assertSame(first, depo.add(observer))
		assertEquals(1, depo.size)
		assertTrue(observer in depo)
		depo(1)
		first.cancel()
		assertTrue(depo.isEmpty())
		assertFalse(observer in depo)
		depo(2)

		// a stale handle does not remove the re-added observer
		depo.add(observer)
		first.cancel()
		depo(3)
		assertTrue(depo.remove(observer))
		assertFalse(depo.remove(observer))
		depo(4)

		val other: (Int) -> Unit = { calls += -it }
		depo.add(observer)
		depo.add(other)
		depo.add { calls += 100 + it }
		depo.remove(other)
		depo(5)
		assertEquals(listOf(1, 3, 5, 105), calls)
		depo.cancel()
		assertTrue(depo.isEmpty())
	}

	@Test
	fun testDepoHooks() {
		val events = mutableListOf<String>()
		val depo = OperationDepo0({ events += "fill" }, { events += "empty" })
		val a = depo.add { events += "a" }
		depo.add { events += "b" }
		a.cancel()
		depo.clear()
		depo.clear()
		val c = depo.add { events += "c" }
		depo.remove { }
		c.cancel()
		depo.add { events += "d" }
		depo.add { events += "e" }
		depo.invokeAndCancel()
		depo.cancel()
		assertEquals(listOf("fill", "empty", "fill", "empty", "fill", "empty", "d", "e"), events)
	}

	@Test
	fun testDepoHookErrorDoesNotLoseObservers() {
		val calls = mutableListOf<String>()
		val depo = OperationDepo0(null) { error("empty") }
		depo.add { calls += "a" }
		depo.add { error("b") }
		val error = assertFailsWith<IllegalStateException> { depo.invokeAndCancel() }
		assertEquals("empty", error.message)
		assertEquals(listOf("b"), error.suppressed.map { it.message })
		assertEquals(listOf("a"), calls)
		assertTrue(depo.isEmpty())
	}

	@Test
	fun testDepoConcurrent() {
		val depo = OperationDepo1<Int>({}, {})
		val running = AtomicBoolean(true)
		val failure = AtomicReference<Throwable>()
		val start = CountDownLatch(1)
		val mutators = List(4) { n ->
			thread {
				try {
					start.await()
					repeat(20_000) { i ->
						// capturing, so every observer is a distinct object
						val observer: (Int) -> Unit = { check(it != -i) }
						val handle = depo.add(observer)
						if (i % 2 == 0) handle.cancel()
						else depo.remove(observer)
						if (i % 100 == n) depo.clear()
					}
				}
				catch (e: Throwable) {
					failure.compareAndSet(null, e)
				}
			}
		}
		val invoker = thread {
			try {
				start.await()
				while (running.get()) {
					depo(1)
				}
			}
			catch (e: Throwable) {
				failure.compareAndSet(null, e)
			}
		}
		start.countDown()
		mutators.forEach { it.join() }
		running.set(false)
		invoker.join()
		assertNull(failure.get())
		depo.clear()
		assertTrue(depo.isEmpty())
	}
}
