package org.shypl.tool.utils.event

import org.shypl.tool.utils.Cancelable
import org.shypl.tool.utils.assistant.ExecutorAssistant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestEventCore {
	private sealed interface E
	private open class Parent(val id: Int) : E
	private class Child(id: Int) : Parent(id)
	private class Other : E
	
	@Test
	fun testEventEmergerShallowAndDeep() {
		val shallow = EventEmerger.Shallow<E>()
		assertEquals(listOf(Child::class), shallow.emerge(Child::class).toList())
		
		val deep = EventEmerger.Deep(E::class)
		val childTypes = deep.emerge(Child::class).toList()
		assertTrue(childTypes.contains(Child::class))
		assertTrue(childTypes.contains(Parent::class))
		assertTrue(childTypes.contains(E::class))
		
		assertTrue(deep.emerge(String::class).isEmpty())

		val otherTypes = deep.emerge(Other::class).toList()
		assertTrue(otherTypes.contains(Other::class))
		assertTrue(otherTypes.contains(E::class))

		val rootTypes = deep.emerge(E::class).toList()
		assertEquals(listOf(E::class), rootTypes)
	}
	
	@Test
	fun testDirectEventChannelDeferredDispatchCancelAndClear() {
		val errors = mutableListOf<String>()
		val channel = DirectEventChannel(
			EventEmerger.Deep(E::class),
		) { message, _ -> errors += message }
		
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
		val channel = DirectEventChannel(
			EventEmerger.Deep(E::class),
		) { message, _ -> errors += message }
		var successful = 0
		
		channel.observeEvent<Other> { error("boom") }
		channel.observeEvent<Other> { ++successful }
		
		channel.dispatchEvent(Other())
		
		assertEquals(1, successful)
		assertEquals(listOf("DirectEventChannel run code uncaught error"), errors)
	}
	
	@Test
	fun testWorkerEventChannelAndObserveEventExtension() {
		val errors = mutableListOf<String>()
		val executor = Executors.newSingleThreadExecutor()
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
			assertEquals(listOf("WorkerEventChannel run code uncaught error"), errors)
			
			parentCancelable.cancel()
			channel.clear()
			val noCalls = CountDownLatch(1)
			channel.observeEvent<Other> { noCalls.countDown() }
			channel.clear()
			channel.dispatchEvent(Other())
			assertFalse(noCalls.await(200, TimeUnit.MILLISECONDS))
		}
		finally {
			executor.shutdownNow()
		}
	}
}
