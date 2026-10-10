package org.shypl.tool.utils.collections

import kotlin.test.Test
import java.io.ObjectOutputStream
import java.io.ObjectInputStream
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
	
	@Test
	fun testNullKeyMoveByValue() {
		val map = HashBiMap<Int?, String?>(10)
		
		map[null] = "A"
		map[1] = "A"
		
		assertFalse(map.containsKey(null), "Old null key must be removed after value moved")
		assertEquals("A", map[1])
		assertEquals(1, map.getByValue("A"))
	}
	
	@Test
	fun testNullValueMoveByValue() {
		val map = HashBiMap<Int?, String?>(10)
		
		map[1] = null
		map[2] = null
		
		assertFalse(map.containsKey(1), "Old key must be removed after null value moved")
		assertTrue(map.containsKey(2))
		assertEquals(2, map.getByValue(null))
		
		map.remove(2)
		assertNull(map.getByValue(null))
	}
	
	@Test
	fun testEntrySetValueSyncsReverse() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		map.entries.first { it.key == 1 }.setValue("Z")
		
		assertEquals("Z", map[1])
		assertEquals(1, map.getByValue("Z"))
		assertNull(map.getByValue("A"))
	}
	
	@Test
	fun testEntrySetValueRejectsForeignValue() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		val entry = map.entries.first { it.key == 1 }
		
		assertFailsWith<IllegalArgumentException> { entry.setValue("B") }
		assertEquals("A", map[1])
		assertEquals(2, map.getByValue("B"))
		assertEquals("A", entry.setValue("A"))
	}
	
	@Test
	fun testViewsRemovalSyncsReverse() {
		val map = mutableBiMapOf(1 to "A", 2 to "B", 3 to "C", 4 to "D")
		
		map.keys.remove(1)
		map.values.removeIf { it == "B" }
		val iterator = map.entries.iterator()
		while (iterator.hasNext()) {
			if (iterator.next().key == 3) iterator.remove()
		}
		
		assertEquals(mapOf(4 to "D"), map)
		assertNull(map.getByValue("A"))
		assertNull(map.getByValue("B"))
		assertNull(map.getByValue("C"))
		assertEquals(4, map.getByValue("D"))
	}
	
	@Test
	fun testDefaultMethodsKeepBijection() {
		val map = mutableBiMapOf(1 to "A")
		
		assertEquals("A", map.putIfAbsent(1, "X"))
		assertNull(map.putIfAbsent(2, "B"))
		assertEquals("BB", map.compute(2) { _, v -> v + "B" })
		map.replaceAll { _, v -> v.lowercase() }
		
		assertEquals(mapOf(1 to "a", 2 to "bb"), map)
		assertEquals(1, map.getByValue("a"))
		assertEquals(2, map.getByValue("bb"))
		assertNull(map.getByValue("B"))
	}
	
	@Test
	fun testKeysAndValuesViews() {
		val map = mutableBiMapOf(1 to "A", 2 to "B", 3 to "C", 4 to "D")
		
		assertTrue(map.keys.contains(1))
		assertTrue(map.values.contains("A"))
		assertFalse(map.values.contains("Z"))
		assertTrue(map.values.remove("A"))
		assertFalse(map.values.remove("A"))
		assertFalse(map.keys.remove(1))
		assertTrue(map.keys.remove(2))
		
		val keys = map.keys.iterator()
		while (keys.hasNext()) {
			if (keys.next() == 3) keys.remove()
		}
		
		assertEquals(mapOf(4 to "D"), map)
		assertNull(map.getByValue("A"))
		assertNull(map.getByValue("B"))
		assertNull(map.getByValue("C"))
		assertFailsWith<UnsupportedOperationException> { map.keys.add(5) }
		assertFailsWith<UnsupportedOperationException> { map.values.add("E") }
		
		map.values.clear()
		assertTrue(map.isEmpty())
		assertNull(map.getByValue("D"))
	}
	
	@Test
	fun testEntriesContainsAndRemove() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		val foreign = mapOf(1 to "A", 2 to "X").entries
		
		assertTrue(map.entries.contains(foreign.first()))
		assertFalse(map.entries.contains(foreign.last()))
		assertFalse(map.entries.remove(foreign.last()))
		assertTrue(map.entries.remove(foreign.first()))
		
		assertEquals(mapOf(2 to "B"), map)
		assertNull(map.getByValue("A"))
	}
	
	@Test
	fun testStaleEntrySetValue() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		val entry = map.entries.first { it.key == 1 }
		map.remove(1)
		
		assertFailsWith<IllegalStateException> { entry.setValue("Z") }
		assertEquals(mapOf(2 to "B"), map)
		assertNull(map.getByValue("Z"))
		assertNull(map.getByValue("A"))
	}
	
	@Test
	fun testStaleEntrySetValueAfterReput() {
		val map = mutableBiMapOf(1 to "A")
		val entry = map.entries.first()
		map.remove(1)
		map[1] = "A"
		
		assertEquals("A", entry.setValue("Q"))
		assertEquals(mapOf(1 to "Q"), map)
		assertEquals(1, map.getByValue("Q"))
		assertNull(map.getByValue("A"))
	}
	
	@Test
	fun testReplaceAllSwap() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		map.replaceAll { k, _ -> if (k == 1) "B" else "A" }
		
		assertEquals(mapOf(1 to "B", 2 to "A"), map)
		assertEquals(1, map.getByValue("B"))
		assertEquals(2, map.getByValue("A"))
	}
	
	@Test
	fun testReplaceAllIsAtomic() {
		val map = mutableBiMapOf(1 to "A", 2 to "B", 3 to "C")
		
		assertFailsWith<IllegalArgumentException> { map.replaceAll { _, _ -> "X" } }
		assertFailsWith<IllegalStateException> { map.replaceAll { k, v -> if (k == 3) error("fail") else v + v } }
		
		assertEquals(mapOf(1 to "A", 2 to "B", 3 to "C"), map)
		assertEquals(1, map.getByValue("A"))
		assertNull(map.getByValue("AA"))
	}
	
	@Test
	fun testSerialization() {
		val map = mutableBiMapOf(1 to "A", 2 to "B")
		val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).use { o -> o.writeObject(map) } }.toByteArray()
		@Suppress("UNCHECKED_CAST")
		val restored = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() } as MutableBiMap<Int, String>
		
		assertEquals(map, restored)
		assertEquals(2, restored.getByValue("B"))
		restored[3] = "A"
		assertEquals(mapOf(2 to "B", 3 to "A"), restored)
		assertEquals(3, restored.getByValue("A"))
	}
}
