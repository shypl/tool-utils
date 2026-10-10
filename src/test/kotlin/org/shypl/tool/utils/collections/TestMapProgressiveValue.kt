package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TestMapProgressiveValue {

    @Test
    fun testEmptyMap() {
        assertFailsWith<IllegalArgumentException> {
            MapProgressiveValue<Int, String>(emptyMap())
        }
    }
	
	@Test
	fun testGetByProgress() {
		val value = MapProgressiveValue(mapOf(10 to "A", 20 to "B", 30 to "C"))
		
		assertEquals("A", value[5])
		assertEquals("A", value[10])
		assertEquals("A", value[15])
		assertEquals("B", value[20])
		assertEquals("B", value[25])
		assertEquals("C", value[30])
		assertEquals("C", value[100])
		
		assertEquals(3, value.elements.size)
		assertEquals("B", ProgressiveValue.fromMap(mapOf(10 to "A", 20 to "B"))[20])
	}

	@Test
	fun testElementsOrder() {
		val value = MapProgressiveValue(mapOf(30 to "C", 10 to "A", 20 to "B"))
		assertEquals(10, value.elements[0].first)
		assertEquals(20, value.elements[1].first)
		assertEquals(30, value.elements[2].first)
	}
	
	@Test
	fun testBinarySearchBounds() {
		val single = MapProgressiveValue(mapOf(10 to "A"))
		assertEquals("A", single[0])
		assertEquals("A", single[10])
		assertEquals("A", single[20])
		
		val value = MapProgressiveValue((1..100).associate { it * 10 to it })
		for (p in 0..1100) {
			assertEquals((p / 10).coerceIn(1, 100), value[p], "progress $p")
		}
	}
}
