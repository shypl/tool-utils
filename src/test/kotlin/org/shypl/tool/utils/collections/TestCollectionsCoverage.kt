package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals

class TestCollectionsCoverage {
	@Test
	fun testBiMap() {
		val map = mapOf(1 to "A", 2 to "B")
		val biMap = map.toBiMap()
		assertEquals("A", biMap[1])
		assertEquals(1, biMap.getByValue("A"))
		
		val mutableBiMap = map.toMutableBiMap()
		mutableBiMap.put(3, "C")
		assertEquals(3, mutableBiMap.size)
		
		val biMapOf = biMapOf(1 to "A")
		assertEquals(1, biMapOf.size)
		
		val mutableBiMapOf = mutableBiMapOf(1 to "A")
		mutableBiMapOf.put(2, "B")
		assertEquals(2, mutableBiMapOf.size)
		
		// clone
		val cloned = (mutableBiMapOf as HashBiMap).clone() as BiMap<*, *>
		assertEquals(2, cloned.size)
	}
	
	@Test
	fun testArrayQueueGrowth() {
		val queue = ArrayQueue<Int>(2)
		queue.add(1)
		queue.add(2)
		queue.add(3) // trigger growth
		assertEquals(3, queue.size)
		assertEquals(1, queue.poll())
		assertEquals(2, queue.poll())
		assertEquals(3, queue.poll())
	}
}
