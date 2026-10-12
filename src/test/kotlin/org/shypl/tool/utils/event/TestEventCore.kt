package org.shypl.tool.utils.event

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.assistant.ExecutorAssistant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestEventCore {
	private sealed interface E
	private open class Parent(val id: Int) : E
	private class Child(id: Int) : Parent(id)
	private class Other : E

	private interface I
	private interface J : I
	private open class A : I
	private class C : A(), J

	private fun interface F : E {
		fun f()
	}

	private fun directChannel(errors: MutableList<String>) = DirectEventChannel(EventEmerger.Deep(E::class)) { message, _ -> errors += message }

	@Test
	fun testEventEmergerShallowAndDeep() {
		val shallow = EventEmerger.Shallow<E>()
		assertEquals(listOf(Child::class), shallow.emerge(Child::class))

		val deep = EventEmerger.Deep(E::class)
		assertEquals(listOf(Child::class, Parent::class, E::class), deep.emerge(Child::class))
		assertSame(deep.emerge(Child::class), deep.emerge(Child::class))

		assertTrue(deep.emerge(String::class).isEmpty())
		assertEquals(listOf(Other::class, E::class), deep.emerge(Other::class))
		assertEquals(listOf(E::class), deep.emerge(E::class))
	}

	@Test
	fun testEventEmergerDeepOrdersSubtypesFirst() {
		val types = EventEmerger.Deep(Any::class).emerge(C::class)
		assertEquals(listOf(C::class, A::class, J::class, I::class, Any::class), types)
	}

	@Test
	fun testEventEmergerDeepSyntheticAndPrimitiveTypes() {
		val lambda = F { }
		val types = EventEmerger.Deep(E::class).emerge(lambda::class)
		assertEquals(listOf(lambda::class, F::class, E::class), types)

		val ints = EventEmerger.Deep(Any::class).emerge(Int::class)
		assertEquals(Int::class, ints.first())
		assertEquals(Any::class, ints.last())
	}

	@Test
	fun testEventEmergerResultIsImmutable() {
		@Suppress("UNCHECKED_CAST")
		val types = EventEmerger.Deep(E::class).emerge(Child::class) as MutableList<KClass<*>>
		assertFailsWith<UnsupportedOperationException> { types.add(Other::class) }
	}

	@Test
	fun testDirectEventChannelDeferredDispatchCancelAndClear() {
		val errors = mutableListOf<String>()
		val channel = directChannel(errors)

		val events = mutableListOf<Int>()
		var selfCancelable: Cancelable = Cancelable.DUMMY
		selfCancelable = channel.observeEvent<Child> {
			events += it.id
			if (it.id == 1) {
				selfCancelable.cancel()
				channel.dispatchEvent(Child(2))
				channel.clear()
			}
		}

		channel.dispatchEvent(Child(1))
		channel.dispatchEvent(Child(3))

		assertEquals(listOf(1), events)
		assertTrue(errors.isEmpty())
	}

	@Test
	fun testDirectEventChannelErrorIsolation() {
		val errors = mutableListOf<String>()
		val channel = directChannel(errors)
		var successful = 0

		channel.observeEvent<Other> { error("boom") }
		channel.observeEvent<Other> { ++successful }

		channel.dispatchEvent(Other())

		assertEquals(1, successful)
		assertEquals(listOf("DirectEventChannel observer uncaught error on ${Other::class.java.name}"), errors)
	}

	@Test
	fun testDirectEventChannelObserveDuringDelivery() {
		val errors = mutableListOf<String>()
		val channel = directChannel(errors)
		val same = mutableListOf<Int>()
		val parent = mutableListOf<Int>()

		channel.observeEvent<Child> {
			if (it.id == 1) {
				channel.observeEvent<Child> { e -> same += e.id }
				channel.observeEvent<Parent> { e -> parent += e.id }
			}
		}

		channel.dispatchEvent(Child(1))
		channel.dispatchEvent(Child(2))

		assertEquals(listOf(2), same)
		assertEquals(listOf(2), parent)
		assertTrue(errors.isEmpty())
	}

	@Test
	fun testDirectEventChannelFifo() {
		val channel = directChannel(mutableListOf())
		val events = mutableListOf<Int>()

		channel.observeEvent<Child> {
			events += it.id
			when (it.id) {
				1 -> {
					channel.dispatchEvent(Child(2))
					channel.dispatchEvent(Child(3))
				}
				2 -> channel.dispatchEvent(Child(4))
			}
		}
		channel.dispatchEvent(Child(1))

		assertEquals(listOf(1, 2, 3, 4), events)
	}

	@Test
	fun testDirectEventChannelSequentialCalls() {
		val channel = directChannel(mutableListOf())
		val canceled = mutableListOf<Int>()
		val late = mutableListOf<Int>()
		val cleared = mutableListOf<Int>()
		var cancelable: Cancelable = Cancelable.DUMMY

		channel.observeEvent<Child> {
			when (it.id) {
				1 -> {
					channel.observeEvent<Other> { cleared += 0 }
					channel.dispatchEvent(Child(2))
					cancelable.cancel()
					channel.observeEvent<Child> { e -> late += e.id }
					channel.clear()
					channel.observeEvent<Child> { e -> cleared += e.id }
				}
				2 -> channel.dispatchEvent(Child(3))
			}
		}
		cancelable = channel.observeEvent<Child> { canceled += it.id }

		channel.dispatchEvent(Child(1))
		channel.dispatchEvent(Child(4))
		channel.dispatchEvent(Other())

		// Child(2) is dispatched before the cancel, Child(3) after it
		assertEquals(listOf(1, 2), canceled)
		// Observed after Child(2) is dispatched, cleared before Child(3) is delivered
		assertEquals(emptyList(), late)
		// Observed after the clear, Child(3) is dispatched (during Child(2) delivery) after it
		assertEquals(listOf(3, 4), cleared)
	}

	@Test
	fun testDirectEventChannelManyObserversPerType() {
		val channel = DirectEventChannel(EventEmerger.Shallow<E>(), { _, _ -> }, true)
		val events = mutableListOf<String>()
		val cancelables = (0 until 5).map { i -> channel.observeEvent<Child> { events += "$i:${it.id}" } }

		channel.dispatchEvent(Child(1))
		cancelables[1].cancel()
		cancelables[3].cancel()
		channel.dispatchEvent(Child(2))

		assertEquals(listOf("0:1", "1:1", "2:1", "3:1", "4:1", "0:2", "2:2", "4:2"), events)
	}

	@Test
	fun testShallowChannelDeliversToExactClassOnly() {
		val channel = DirectEventChannel(EventEmerger.Shallow<E>(), { _, _ -> })
		val events = mutableListOf<String>()
		channel.observeEvent<Parent> { events += "parent:${it.id}" }
		channel.observeEvent<Child> { events += "child:${it.id}" }

		channel.dispatchEvent(Child(1))
		channel.dispatchEvent(Parent(2))

		assertEquals(listOf("child:1", "parent:2"), events)
	}

	@Test
	fun testCanceledObserverReleasesFunction() {
		val channel = directChannel(mutableListOf())
		val canceled = channel.observeEvent<Child> { }
		val cleared = channel.observeEvent<Other> { }

		canceled.cancel()
		channel.clear()

		assertEquals(null, (canceled as EventObservers.Observer).fn)
		assertEquals(null, (cleared as EventObservers.Observer).fn)
	}

	@Test
	fun testDirectEventChannelEmergeError() {
		val errors = mutableListOf<String>()
		var fail = true
		val emerger = object : EventEmerger<E> {
			override fun emerge(type: KClass<*>): List<KClass<out E>> {
				if (fail) error("boom")
				return EventEmerger.Shallow<E>().emerge(type)
			}
		}
		val channel = DirectEventChannel(emerger) { message, _ -> errors += message }
		val events = mutableListOf<Int>()
		channel.observeEvent<Child> { events += it.id }

		channel.dispatchEvent(Child(1))
		fail = false
		channel.dispatchEvent(Child(2))

		assertEquals(listOf(2), events)
		assertEquals(listOf("DirectEventChannel failed to emerge types of ${Child::class.java.name}"), errors)
	}

	@Test
	fun testDirectEventChannelObserverErrorKeepsQueuedCalls() {
		val errors = mutableListOf<String>()
		val channel = directChannel(errors)
		val events = mutableListOf<Int>()

		channel.observeEvent<Child> {
			if (it.id == 1) {
				channel.dispatchEvent(Child(2))
				error("boom")
			}
			events += it.id
		}

		channel.dispatchEvent(Child(1))
		channel.dispatchEvent(Child(3))

		assertEquals(listOf(2, 3), events)
		assertEquals(1, errors.size)
	}

	@Test
	fun testWorkerEventChannelAndObserveEventExtension() {
		val errors = CopyOnWriteArrayList<String>()
		val executor = ScheduledThreadPoolExecutor(1)
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		val channel = WorkerEventChannel(
			assistant,
			EventEmerger.Deep(E::class),
		) { message, _ -> errors += message }
		val latch = CountDownLatch(2)
		var parentCount = 0

		try {
			val parentCancelable = (channel as EventDealer<E>).observeEvent<Parent> {
				++parentCount
				latch.countDown()
			}
			channel.observeEvent<Child> {
				latch.countDown()
			}
			channel.observeEvent<Child> {
				error("boom")
			}

			channel.dispatchEvent(Child(1))
			assertTrue(latch.await(1, TimeUnit.SECONDS))
			assertEquals(1, parentCount)
			assertEquals(listOf("WorkerEventChannel observer uncaught error on ${Child::class.java.name}"), errors)

			parentCancelable.cancel()
			channel.clear()
			val noCalls = CountDownLatch(1)
			channel.observeEvent<Other> { noCalls.countDown() }
			channel.clear()
			channel.dispatchEvent(Other())
			// delivered after the Other event: when it comes, the Other event is already handled
			val marker = CountDownLatch(1)
			channel.observeEvent<Child> { marker.countDown() }
			channel.dispatchEvent(Child(2))
			assertTrue(marker.await(1, TimeUnit.SECONDS))
			assertEquals(1, noCalls.count, "Cleared observer is not called")
		}
		finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun testWorkerEventChannelSequentialCalls() {
		val executor = ScheduledThreadPoolExecutor(2)
		val assistant = ExecutorAssistant(executor) { _, _ -> }
		val errors = CopyOnWriteArrayList<String>()

		try {
			repeat(200) {
				val channel = WorkerEventChannel(assistant, EventEmerger.Shallow<E>()) { message, _ -> errors += message }
				val events = CopyOnWriteArrayList<String>()

				channel.dispatchEvent(Child(0))
				channel.clear()
				channel.observeEvent<Child> { events += "a${it.id}" }
				channel.dispatchEvent(Child(1))
				val b = channel.observeEvent<Child> { events += "b${it.id}" }
				channel.dispatchEvent(Child(2))
				b.cancel()
				channel.dispatchEvent(Child(3))

				val done = CountDownLatch(1)
				channel.observeEvent<Other> { done.countDown() }
				channel.dispatchEvent(Other())
				assertTrue(done.await(1, TimeUnit.SECONDS))
				assertEquals(listOf("a1", "a2", "b2", "a3"), events)
			}
			assertTrue(errors.isEmpty())
		}
		finally {
			executor.shutdownNow()
		}
	}
}
