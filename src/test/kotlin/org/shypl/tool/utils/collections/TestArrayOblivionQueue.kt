package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class TestArrayOblivionQueue {
	@Test
	fun `negative capacity`() {
		assertFailsWith<IllegalArgumentException> {
			ArrayOblivionQueue<Int>(-1)
		}
	}
	
	@Test
	fun `zero capacity`() {
		val queue = ArrayOblivionQueue<Int>(0)
		
		assertFalse(queue.add(1))
		assertEquals(null, queue.poll())
	}
	
	@Test
	fun `queue circle`() {
		val queue = ArrayOblivionQueue<Int>(3)
		
		queue.add(1)
		queue.add(2)
		queue.add(3)
		
		assertEquals(1, queue.poll())
		assertEquals(2, queue.poll())
		
		assertEquals(1, queue.size)
		
		queue.add(4)
		queue.add(5)
		
		assertEquals(3, queue.poll())
		assertEquals(4, queue.poll())
		assertEquals(5, queue.poll())
		assertEquals(null, queue.poll())
		
		assertEquals(0, queue.size)
		
		queue.add(1)
		queue.add(2)
		queue.add(3)
		queue.add(4)
		queue.add(5)
		
		assertEquals(3, queue.size)
		
		assertEquals(3, queue.poll())
		assertEquals(4, queue.poll())
		assertEquals(5, queue.poll())
		assertEquals(null, queue.poll())
		
		queue.add(6)
		queue.add(7)
		queue.add(8)
		queue.add(9)
		queue.add(10)
		queue.add(11)
		queue.add(12)
		queue.add(13)
		queue.add(14)
		
		assertEquals(3, queue.size)
		
		assertEquals(12, queue.poll())
		assertEquals(13, queue.poll())
		assertEquals(14, queue.poll())
		assertEquals(null, queue.poll())
		
		assertEquals(0, queue.size)
	}

	@Test
	fun `get after wrap`() {
		val queue = ArrayOblivionQueue<Int>(3)
		(1..5).forEach { queue.add(it) }
		
		// the oldest are forgotten, the rest crosses the array end
		assertEquals(listOf(3, 4, 5), List(queue.size) { queue.get(it) })
		assertFailsWith<IndexOutOfBoundsException> { queue.get(3) }
	}
	
	@Test
	fun `get and clear`() {
		val queue = ArrayOblivionQueue<Int>(3)
		queue.add(1)
		queue.add(2)
		assertEquals(1, queue.get(0))
		assertEquals(2, queue.get(1))

		queue.clear()
		assertEquals(0, queue.size)
		assertNull(queue.poll())
	}
}
