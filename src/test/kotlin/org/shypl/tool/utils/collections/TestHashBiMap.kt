package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TestHashBiMap {
	@Test
	fun testPutAndGet() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.put(2, "B")

		assertEquals("A", map[1])
		assertEquals("B", map[2])
		assertEquals(1, map.getByValue("A"))
		assertEquals(2, map.getByValue("B"))
	}

	@Test
	fun testUpdateValue() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.put(1, "B")

		assertEquals("B", map[1])
		assertEquals(1, map.getByValue("B"))
		assertNull(map.getByValue("A"), "Old value 'A' should be removed from reverse map")
	}

	@Test
	fun testUpdateKeyForExistingValue() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.put(2, "A")

		assertEquals("A", map[2])
		assertEquals(2, map.getByValue("A"))
		assertNull(map[1], "Old key 1 should be removed because value 'A' moved to key 2")
		assertEquals(1, map.size)
	}

	@Test
	fun testRemove() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.remove(1)

		assertNull(map[1])
		assertNull(map.getByValue("A"))
		assertEquals(0, map.size)
	}

	@Test
	fun testClear() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.clear()

		assertNull(map[1])
		assertNull(map.getByValue("A"))
		assertEquals(0, map.size)
	}

	@Test
	fun testPutAll() {
		val map = HashBiMap<Int, String>(10)
		map.put(1, "A")
		map.put(2, "B")

		val other = mapOf(2 to "C", 3 to "A")
		map.putAll(other)

		assertEquals(2, map.size)
		assertEquals("C", map[2])
		assertEquals("A", map[3])
		assertEquals(2, map.getByValue("C"))
		assertEquals(3, map.getByValue("A"))
		assertNull(map[1])
		assertNull(map.getByValue("B"))
	}
}
