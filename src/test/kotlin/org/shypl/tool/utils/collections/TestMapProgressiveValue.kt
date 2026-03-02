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
		assertEquals("C", value[100])
		
		assertEquals(3, value.elements.size)
		assertEquals("B", ProgressiveValue.fromMap(mapOf(10 to "A", 20 to "B"))[20])
	}
}
