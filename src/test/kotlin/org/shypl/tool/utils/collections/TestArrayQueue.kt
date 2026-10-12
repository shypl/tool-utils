package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TestArrayQueue {
	@Test
	fun `negative capacity`() {
		assertFailsWith<IllegalArgumentException> {
			ArrayQueue<Int>(-1)
		}
	}
	
	@Test
	fun `queue circle`() {
		val queue = ArrayQueue<Int>(3)
		
		queue.add(1)
		queue.add(2)
		queue.add(3)
		
		assertEquals(1, queue.poll())
		assertEquals(2, queue.poll())
		
		queue.add(4)
		queue.add(5)
		
		assertEquals(3, queue.poll())
		assertEquals(4, queue.poll())
		assertEquals(5, queue.poll())
		assertEquals(null, queue.poll())
		
		queue.add(1)
		queue.add(2)
		queue.add(3)
		queue.add(4)
		queue.add(5)
		
		assertEquals(1, queue.poll())
		assertEquals(2, queue.poll())
		assertEquals(3, queue.poll())
		
		queue.add(6)
		queue.add(7)
		queue.add(8)
		queue.add(9)
		queue.add(10)
		queue.add(11)
		queue.add(12)
		queue.add(13)
		queue.add(14)
		
		assertEquals(4, queue.poll())
		assertEquals(5, queue.poll())
		assertEquals(6, queue.poll())
		assertEquals(7, queue.poll())
		assertEquals(8, queue.poll())
		assertEquals(9, queue.poll())
		assertEquals(10, queue.poll())
		assertEquals(11, queue.poll())
		assertEquals(12, queue.poll())
		assertEquals(13, queue.poll())
		assertEquals(14, queue.poll())
		assertEquals(null, queue.poll())
	}
	
	@Test
	fun `resize wrap around`() {
		val queue = ArrayQueue<Int>(3)
		
		queue.add(1)
		queue.add(2)
		queue.add(3)
		
		assertEquals(1, queue.poll())
		assertEquals(2, queue.poll())
		
		queue.add(4)
		queue.add(5)
		
		// head = 2, tail = 2 (wrapped), size = 3: get crosses the array end
		assertEquals(3, queue.get(0))
		assertEquals(4, queue.get(1))
		assertEquals(5, queue.get(2))
		
		// add(6) triggers resize
		queue.add(6)
		
		assertEquals(3, queue.get(0))
		assertEquals(4, queue.get(1))
		assertEquals(5, queue.get(2))
		assertEquals(6, queue.get(3))
		
		assertEquals(3, queue.poll())
		assertEquals(4, queue.poll())
		assertEquals(5, queue.poll())
		assertEquals(6, queue.poll())
	}
	
	@Test
	fun clear() {
		val queue = ArrayQueue<Int>(3)
		queue.add(1)
		queue.add(2)
		queue.clear()
		assertEquals(0, queue.size)
		assertNull(queue.poll())
	}
}
