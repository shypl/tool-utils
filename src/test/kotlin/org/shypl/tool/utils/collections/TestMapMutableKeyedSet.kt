package org.shypl.tool.utils.collections

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TestMapMutableKeyedSet {

    data class Element(val id: Int, val name: String)

    @Test
    fun testRemove() {
        val set = mutableKeyedSetOf(Element::id)
        val e1 = Element(1, "A")
        val e2 = Element(1, "B")

        set.add(e1)
        assertTrue(set.contains(e1))
        assertTrue(set.contains(e2), "Membership is determined by key")

        val removed = set.remove(e2)
        
        assertTrue(removed, "e2 has the same key as e1, so e1 must be removed")
        assertFalse(set.contains(e1))
        assertEquals(0, set.size)
        assertFalse(set.remove(e2))
    }
	
	@Test
	fun testAddAll() {
		val set = mutableKeyedSetOf(Element::id)
		val e1 = Element(1, "A")
		val e2 = Element(2, "B")
		val e3 = Element(1, "C")
		
		set.addAll(listOf(e1, e2, e3))
		
		assertEquals(2, set.size)
		assertTrue(set.contains(e2))
		assertTrue(set.contains(e3))
		assertEquals(e3, set[1], "e1 should be replaced by e3 due to same id")
	}
	
	@Test
	fun testRemoveAll() {
		val set = mutableKeyedSetOf(Element::id)
		val e1 = Element(1, "A")
		val e2 = Element(2, "B")
		set.addAll(listOf(e1, e2))
		
		set.removeAll(listOf(e1))
		assertEquals(1, set.size)
		assertTrue(set.contains(e2))
		assertFalse(set.contains(e1))
	}
}
